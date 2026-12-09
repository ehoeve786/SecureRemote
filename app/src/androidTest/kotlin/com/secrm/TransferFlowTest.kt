package com.secrm

import android.content.ContentValues
import android.net.Uri
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.secrm.core.domain.sha256
import com.secrm.core.domain.toHex
import com.secrm.core.ssh.SftpClient
import com.secrm.ui.sftp.Clip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.util.Random

/**
 * Files over the app's own SFTP controller against the CI test hosts: upload from the phone, download to the phone,
 * and a cross-host paste that loses its connection part way and must resume to an exact copy. The system file picker
 * is not driven; the tests hand the controller MediaStore URIs, as the picker would.
 */
@RunWith(AndroidJUnit4::class)
class TransferFlowTest {
    private val app get() = TestEnv.app
    private val dir = "/tmp/secrm-it"
    private val created = mutableListOf<Uri>()

    @Before fun setUp() {
        TestEnv.clearStore()
        TestEnv.healHostB()
        listOf(TestEnv.portA, TestEnv.portB).forEach { p -> TestEnv.sftp(p) { runCatching { it.mkdir(dir) } } }
    }

    @After fun tearDown() {
        TestEnv.healHostB()
        created.forEach { runCatching { app.contentResolver.delete(it, null, null) } }
    }

    private fun randomBytes(n: Int, seed: Long) = ByteArray(n).also { Random(seed).nextBytes(it) }

    /** A file in the phone's Downloads, as the system picker would hand one over. */
    private fun phoneFile(name: String, bytes: ByteArray?): Uri {
        val v = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/secrm-it")
        }
        val uri = requireNotNull(app.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v))
        created += uri
        if (bytes != null) app.contentResolver.openOutputStream(uri)!!.use { it.write(bytes) }
        return uri
    }

    private fun remoteSha(port: Int, path: String) = TestEnv.sftp(port) { c ->
        bytesSha(ByteArrayOutputStream().also { c.download(path, it) }.toByteArray())
    }

    private fun bytesSha(b: ByteArray) = sha256(b).toHex()

    /** Waits until [files] has no transfer running or queued and [done] holds (a fast transfer may end unseen). */
    private fun waitIdle(files: com.secrm.ui.sftp.SftpController, timeoutMs: Long = 120_000, done: () -> Boolean) =
        TestEnv.waitFor("transfer finished", timeoutMs) {
            files.state.value.transfer == null && files.state.value.queued == 0 && done()
        }

    private fun remoteSize(port: Int, path: String) = TestEnv.sftp(port) { it.sizeOf(path) }

    @Test fun uploadThenDownloadIsByteExact() {
        val data = randomBytes(6 * 1024 * 1024 + 123, 1)
        val files = TestEnv.connect(TestEnv.savedHost("hostA", TestEnv.portA)).files
        runBlocking(Dispatchers.Main) { files.open(dir) }
        TestEnv.waitFor("listing") { files.state.value.path == dir && !files.state.value.loading }

        runBlocking(Dispatchers.Main) { files.upload(listOf(phoneFile("up.bin", data))) }
        waitIdle(files) { remoteSize(TestEnv.portA, "$dir/up.bin") == data.size.toLong() }
        assertEquals(bytesSha(data), remoteSha(TestEnv.portA, "$dir/up.bin"))

        val entry = TestEnv.sftp(TestEnv.portA) { c -> c.list(dir).first { it.name == "up.bin" } }
        val dest = phoneFile("down.bin", null)
        runBlocking(Dispatchers.Main) { files.download(entry, dest) }
        waitIdle(files) { (app.contentResolver.openInputStream(dest)?.use { it.available() } ?: 0) > 0 }
        val got = app.contentResolver.openInputStream(dest)!!.use { it.readBytes() }
        assertTrue("downloaded bytes match", data.contentEquals(got))
    }

    @Test fun pasteAcrossHostsResumesAfterACut() {
        val data = randomBytes(24 * 1024 * 1024, 2)
        TestEnv.sftp(TestEnv.portA) { c -> c.upload(data.inputStream(), "$dir/big.bin") }
        val a = TestEnv.connect(TestEnv.savedHost("hostA", TestEnv.portA)).files
        val b = TestEnv.connect(TestEnv.savedHost("hostB", TestEnv.portB)).files
        runBlocking(Dispatchers.Main) { a.open(dir); b.open(dir) }
        TestEnv.waitFor("listings") { a.state.value.entries.any { it.name == "big.bin" } && b.state.value.path == dir }
        runCatching { TestEnv.sftp(TestEnv.portB) { it.removeQuietly("$dir/big.bin") } }

        // Host B's connections are cut after about 6 MB; once the paste reports it is resuming, the link heals.
        TestEnv.cutHostBAfter(6L * 1024 * 1024)
        val entry = a.state.value.entries.first { it.name == "big.bin" }
        runBlocking(Dispatchers.Main) {
            app.sessions.setClip(Clip("hostA", listOf(entry), cut = false))
            b.paste()
        }
        TestEnv.waitFor("paste resuming", 60_000) { b.state.value.transfer?.name?.contains("resuming") == true }
        TestEnv.healHostB()
        waitIdle(b, 180_000) { remoteSize(TestEnv.portB, "$dir/big.bin") == data.size.toLong() }
        assertEquals(bytesSha(data), remoteSha(TestEnv.portB, "$dir/big.bin"))
    }
}
