package com.secrm.core.ssh

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

class SftpPipeTest {
    private val chunk = ByteArray(32 * 1024) { it.toByte() }

    // A source that writes as fast as the pipe takes it, like a fast download.
    private val endless: suspend (OutputStream) -> Unit = { out -> while (true) out.write(chunk) }

    // An upload that fails part way, like a full disk or a dropped session on the destination.
    private val failsPartWay: suspend (InputStream) -> Unit = { input ->
        val buf = ByteArray(8192)
        repeat(20) { input.read(buf) }
        throw IllegalStateException("destination failed")
    }

    @Test fun aFailedUploadReportsItsOwnErrorNotPipeClosed() = runBlocking {
        repeat(50) {
            val err = runCatching { SftpClient.pipe(endless, failsPartWay) }.exceptionOrNull()
            err as SftpStreamException
            assertEquals("writing the destination", err.side)
            assertEquals("destination failed", err.cause?.message)
        }
    }

    @Test fun aFailedDownloadIsReportedEvenThoughTheUploadSawTheEnd() = runBlocking {
        var uploaded = 0
        val err = runCatching {
            SftpClient.pipe(
                produce = { out -> repeat(3) { out.write(chunk) }; throw IllegalStateException("source failed") },
                consume = { input -> uploaded = input.readBytes().size },
            )
        }.exceptionOrNull()
        err as SftpStreamException
        assertEquals("reading the source", err.side)
        assertEquals("source failed", err.cause?.message)
        assertEquals(3L * chunk.size, err.bytes)
        assertEquals(3 * chunk.size, uploaded)
    }

    // The case behind "java.io.IOException: Pipe closed" on the phone: the upload returned before the download ended.
    @Test fun anUploadThatStopsEarlyIsReportedAsSuch() = runBlocking {
        val err = runCatching {
            SftpClient.pipe(endless, consume = { input -> input.read(ByteArray(1000)) })
        }.exceptionOrNull()
        err as SftpStreamException
        assertEquals("writing the destination", err.side)
        assertTrue(err.message, err.message!!.contains("stopped reading before the source finished"))
    }

    @Test fun copiesEveryByte() = runBlocking {
        val data = ByteArray(3 * 1024 * 1024 + 7) { (it * 31).toByte() }
        val got = ByteArrayOutputStream()
        SftpClient.pipe(produce = { it.write(data) }, consume = { it.copyTo(got) })
        assertArrayEquals(data, got.toByteArray())
    }
}
