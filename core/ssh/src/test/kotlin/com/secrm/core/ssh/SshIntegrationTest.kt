package com.secrm.core.ssh

import kotlinx.coroutines.runBlocking
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.auth.password.PasswordAuthenticator
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.apache.sshd.server.Environment
import org.apache.sshd.server.ExitCallback
import org.apache.sshd.server.channel.ChannelSession
import org.apache.sshd.server.command.Command
import org.apache.sshd.server.shell.ShellFactory
import org.apache.sshd.sftp.server.SftpSubsystemFactory
import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import kotlin.concurrent.thread

/** A shell that echoes what it reads: a real channel round trip without a process behind it. */
private class EchoShell : Command {
    private lateinit var input: InputStream
    private lateinit var output: OutputStream
    private var exit: ExitCallback? = null
    private var worker: Thread? = null

    override fun setInputStream(input: InputStream) { this.input = input }
    override fun setOutputStream(output: OutputStream) { this.output = output }
    override fun setErrorStream(err: OutputStream) {}
    override fun setExitCallback(callback: ExitCallback) { exit = callback }

    override fun start(channel: ChannelSession, env: Environment) {
        worker = thread(isDaemon = true) {
            val buf = ByteArray(256)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                output.write(buf, 0, n)
                output.flush()
            }
            exit?.onExit(0)
        }
    }

    override fun destroy(channel: ChannelSession) { worker?.interrupt() }
}

/**
 * An exec command for the test server: `true` exits 0, `false` exits 1, `echo X` prints X and exits 0. Like a real
 * sshd it sends the output's EOF first and the exit status a moment later, which is the order that made fast
 * commands read JSch's -1 when the status was taken before the channel closed.
 */
private class FakeExec(private val command: String) : Command {
    private lateinit var output: OutputStream
    private var exit: ExitCallback? = null

    override fun setInputStream(input: InputStream) {}
    override fun setOutputStream(output: OutputStream) { this.output = output }
    override fun setErrorStream(err: OutputStream) {}
    override fun setExitCallback(callback: ExitCallback) { exit = callback }

    override fun start(channel: ChannelSession, env: Environment) {
        thread(isDaemon = true) {
            val code = when {
                command == "true" -> 0
                command == "false" -> 1
                command.startsWith("echo ") -> { output.write((command.removePrefix("echo ") + "\n").toByteArray()); 0 }
                else -> 127
            }
            output.flush()
            // EOF now; the exit status follows. sendEof is protected; closing the stream does not send EOF by itself.
            org.apache.sshd.common.channel.AbstractChannel::class.java.getDeclaredMethod("sendEof")
                .apply { isAccessible = true }.invoke(channel)
            Thread.sleep(300)
            exit?.onExit(code)
        }
    }

    override fun destroy(channel: ChannelSession) {}
}

/**
 * Runs the client against an in-process OpenSSH-compatible server (password auth, a shell and the
 * SFTP subsystem), so the same SSH session carries a terminal and SFTP at once, as on a real host.
 */
class SshIntegrationTest {
    private val user = "iq"
    private val password = "secret"
    private lateinit var server: SshServer
    private lateinit var root: Path
    private var port = 0
    private lateinit var ssh: SshClientManager

    /** Reads a stream on a background thread, so tests can wait for text without blocking. */
    private class Pump(input: InputStream) {
        private val out = StringBuilder()
        init {
            thread(isDaemon = true) {
                val buf = ByteArray(4096)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    synchronized(out) { out.append(String(buf, 0, n)) }
                }
            }
        }
        fun text() = synchronized(out) { out.toString() }

        /** Fails with what the shell printed, so a miss is diagnosable from the test report. */
        fun expect(marker: String) {
            val deadline = System.currentTimeMillis() + 10_000
            while (System.currentTimeMillis() < deadline && !synchronized(out) { out.contains(marker) }) Thread.sleep(50)
            assertTrue("no \"$marker\" in shell output: ${text().replace("\n", " | ").take(1000)}", synchronized(out) { out.contains(marker) })
        }

        fun awaitText(marker: String, timeoutMs: Long = 10_000): Boolean {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                if (synchronized(out) { out.contains(marker) }) return true
                Thread.sleep(50)
            }
            return false
        }
    }

    @Before fun startServer() {
        root = Files.createTempDirectory("sshd-root")
        Files.writeString(root.resolve("hello.txt"), "hi there")
        port = ServerSocket(0).use { it.localPort }
        server = SshServer.setUpDefaultServer().apply {
            setPort(this@SshIntegrationTest.port)
            keyPairProvider = SimpleGeneratorHostKeyProvider(root.resolve("hostkey.ser"))
            passwordAuthenticator = PasswordAuthenticator { u, p, _ -> u == user && p == password }
            fileSystemFactory = VirtualFileSystemFactory(root)
            subsystemFactories = listOf(SftpSubsystemFactory())
            shellFactory = ShellFactory { EchoShell() }
            commandFactory = org.apache.sshd.server.command.CommandFactory { _, cmd -> FakeExec(cmd) }
        }
        server.start()
        ssh = SshClientManager()
    }

    @After fun stopServer() {
        ssh.shutdown()
        server.stop(true)
    }

    /** Connects or fails with the client's own state and JSch's log, so the cause shows in the report. */
    private suspend fun connectOrFail() {
        val ok = ssh.connect(config())
        assertTrue("connect failed: ${ssh.state.value} :: ${ssh.recentLog().replace("\n", " | ").take(1500)}", ok)
    }

    private suspend fun shellOrFail() {
        val ok = ssh.ensureShell()
        assertTrue("shell did not open", ok)
    }

    /** The test server's own key, as the owner would approve it. */
    private suspend fun config(pw: String = password) = SshConfig(
        host = "127.0.0.1", port = port, username = user, auth = SshAuth.Password(pw), connectTimeoutMs = 5_000,
        hostKey = requireNotNull(ssh.scanHostKey("127.0.0.1", port)) { "test server gave no host key" },
    )

    @Test fun connectsWithPasswordAndRunsShellCommands() = runBlocking {
        connectOrFail()
        shellOrFail()
        val shell = Pump(ssh.shellInputStream()!!)
        ssh.shellOutputStream()!!.apply { write("MARK-42\n".toByteArray()); flush() }
        shell.expect("MARK-42")
    }

    @Test fun openingSftpLeavesTheTerminalSessionAlive() = runBlocking {
        connectOrFail()
        shellOrFail()
        val shell = Pump(ssh.shellInputStream()!!)
        val typed = ssh.shellOutputStream()!!
        val sftp = SftpClient(ssh)
        try {
            val home = sftp.home()
            assertTrue(sftp.list(home).any { it.name == "hello.txt" })
            val file = SftpClient.join(home, "hello.txt")
            val bytes = ByteArrayOutputStream().also { sftp.download(file, it) }
            assertEquals("hi there", bytes.toString(Charsets.UTF_8))

            typed.write("STILL-2\n".toByteArray()); typed.flush()
            shell.expect("STILL-2")
            assertTrue(ssh.activeSession()?.isConnected == true)
        } finally {
            sftp.close()
        }
    }

    @Test fun downloadTreeCopiesAFolderSkipsLinksAndResumes() = runBlocking {
        val src = Files.createDirectories(root.resolve("route/seg1"))
        Files.writeString(root.resolve("route/a.txt"), "aaa")
        Files.writeString(src.resolve("b.txt"), "bbbbb")
        Files.createSymbolicLink(root.resolve("route/loop"), root.resolve("route"))
        connectOrFail()
        val sftp = SftpClient(ssh)
        val dest = Files.createTempDirectory("dl").toFile()
        try {
            val home = sftp.home()
            val first = sftp.downloadTree(SftpClient.join(home, "route"), dest, maxFiles = 10, maxBytes = 100)
            assertEquals(SftpClient.TreeResult(files = 2, kept = 0, bytes = 8), first.copy(local = emptyList()))
            assertEquals(setOf(java.io.File(dest, "a.txt"), java.io.File(dest, "seg1/b.txt")), first.local.toSet())
            assertEquals("aaa", java.io.File(dest, "a.txt").readText())
            assertEquals("bbbbb", java.io.File(dest, "seg1/b.txt").readText())
            assertFalse(java.io.File(dest, "loop").exists())
            assertEquals(2, sftp.downloadTree(SftpClient.join(home, "route"), dest, 10, 100).kept)
            assertThrows(IllegalArgumentException::class.java) { runBlocking { sftp.downloadTree(SftpClient.join(home, "route"), dest, 10, 7) } }
            assertThrows(IllegalArgumentException::class.java) { runBlocking { sftp.downloadTree(SftpClient.join(home, "route"), dest, 1, 100) } }
            sftp.downloadTree(SftpClient.join(home, "hello.txt"), dest, 1, 100)
            assertEquals("hi there", java.io.File(dest, "hello.txt").readText())
        } finally {
            sftp.close(); dest.deleteRecursively()
        }
    }

    @Test fun listResolvesOnlySomeLinksAndIsDirResolvesTheRest() = runBlocking {
        val dir = Files.createDirectories(root.resolve("links"))
        val target = Files.createDirectories(root.resolve("target"))
        val count = SftpClient.MAX_LINK_STATS + 3
        repeat(count) { Files.createSymbolicLink(dir.resolve("l%03d".format(it)), target) }
        connectOrFail()
        val sftp = SftpClient(ssh)
        try {
            val entries = sftp.list(SftpClient.join(sftp.home(), "links"))
            assertEquals(count, entries.size)
            assertTrue(entries.all { it.isLink })
            // One round trip per resolved link, so a folder of many links stops at the cap.
            assertEquals(SftpClient.MAX_LINK_STATS, entries.count { it.isDir })
            val unresolved = entries.first { !it.isDir }
            assertTrue(sftp.isDir(unresolved.path))
            assertFalse(sftp.isDir(SftpClient.join(sftp.home(), "hello.txt")))
        } finally {
            sftp.close()
        }
    }

    @Test fun streamCopiesALargeFileBetweenTwoClients() = runBlocking {
        val bytes = ByteArray(40 * 1024 * 1024).also { java.util.Random(7).nextBytes(it) }
        Files.write(root.resolve("big.bin"), bytes)
        connectOrFail()
        val other = SshClientManager()
        try {
            assertTrue(other.connect(config()))
            val a = SftpClient(ssh)
            val b = SftpClient(other)
            val home = a.home()
            SftpClient.stream(a, SftpClient.join(home, "big.bin"), b, SftpClient.join(home, "copy.bin"), onProgress = { if (it % (4 * 1024 * 1024) < 40000) Thread.sleep(200) })
            assertTrue(bytes.contentEquals(Files.readAllBytes(root.resolve("copy.bin"))))
            a.close(); b.close()
        } finally {
            other.shutdown()
        }
    }

    @Test fun streamReportsTheUploadsOwnError() = runBlocking {
        Files.write(root.resolve("big.bin"), ByteArray(8 * 1024 * 1024))
        connectOrFail()
        val other = SshClientManager()
        try {
            assertTrue(other.connect(config()))
            val a = SftpClient(ssh)
            val b = SftpClient(other)
            val home = a.home()
            val err = runCatching {
                SftpClient.stream(a, SftpClient.join(home, "big.bin"), b, SftpClient.join(home, "no/such/dir/copy.bin"))
            }.exceptionOrNull()
            assertTrue("got $err", err is SftpStreamException && err.side == "writing the destination")
            assertTrue("got $err", err!!.message!!.contains("No such file"))
            a.close(); b.close()
        } finally {
            other.shutdown()
        }
    }

    @Test fun aTransferCutOffBySessionLossSaysWhy() = runBlocking {
        Files.write(root.resolve("big.bin"), ByteArray(8 * 1024 * 1024))
        connectOrFail()
        val sftp = SftpClient(ssh)
        try {
            val home = sftp.home()
            var cut = false
            // Drops every server-side session once the download has started, as a dead tunnel would.
            val out = object : java.io.OutputStream() {
                override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
                override fun write(b: ByteArray, off: Int, len: Int) {
                    if (!cut) { cut = true; server.activeSessions.toList().forEach { it.close(true) } }
                }
            }
            val err = runCatching { sftp.download(SftpClient.join(home, "big.bin"), out) }.exceptionOrNull()
            assertTrue("got $err", err?.message?.startsWith("SFTP session ended: ") == true)
            assertTrue("got ${err?.message}", err!!.message != "SFTP session ended: no reason given")
        } finally {
            sftp.close()
        }
    }

    @Test fun aStreamCutOffPartWayResumesToAnExactCopy() = runBlocking {
        val bytes = ByteArray(12 * 1024 * 1024).also { java.util.Random(11).nextBytes(it) }
        Files.write(root.resolve("big.bin"), bytes)
        connectOrFail()
        val other = SshClientManager()
        try {
            assertTrue(other.connect(config()))
            val a = SftpClient(ssh)
            val b = SftpClient(other)
            val home = a.home()
            var cut = false
            val retries = mutableListOf<Int>()
            SftpClient.streamResuming(
                a, SftpClient.join(home, "big.bin"), b, SftpClient.join(home, "copy.bin"), bytes.size.toLong(),
                // The first attempt fails part way, as a reset connection would; the retry must append the rest.
                onProgress = { if (!cut && it > 4 * 1024 * 1024) { cut = true; throw IOException("simulated reset") } },
                onRetry = { n, _ -> retries += n }, backoffMs = { 0L },
            )
            assertEquals(listOf(1), retries)
            assertTrue(bytes.contentEquals(Files.readAllBytes(root.resolve("copy.bin"))))
            a.close(); b.close()
        } finally {
            other.shutdown()
        }
    }

    @Test fun aStreamCutOnEveryAttemptKeepsGoingWhileItMakesProgress() = runBlocking {
        val bytes = ByteArray(12 * 1024 * 1024).also { java.util.Random(12).nextBytes(it) }
        Files.write(root.resolve("big.bin"), bytes)
        connectOrFail()
        val other = SshClientManager()
        try {
            assertTrue(other.connect(config()))
            val a = SftpClient(ssh)
            val b = SftpClient(other)
            val home = a.home()
            val step = 1_500_000L
            var nextCut = step
            val retries = mutableListOf<Int>()
            SftpClient.streamResuming(
                a, SftpClient.join(home, "big.bin"), b, SftpClient.join(home, "cut.bin"), bytes.size.toLong(),
                // Every attempt is reset about 1.5 MB after it starts, as on a flaky link; each still adds bytes.
                onProgress = { if (it > nextCut) { nextCut = it + step; throw IOException("simulated reset") } },
                onRetry = { n, _ -> retries += n }, backoffMs = { 0L },
            )
            assertTrue("only ${retries.size} retries", retries.size > SftpClient.STALL_LIMIT + 2)
            assertTrue(bytes.contentEquals(Files.readAllBytes(root.resolve("cut.bin"))))
            a.close(); b.close()
        } finally {
            other.shutdown()
        }
    }

    @Test fun aResumedStreamContinuesAPartialFromAnEarlierRun() = runBlocking {
        val bytes = ByteArray(3 * 1024 * 1024).also { java.util.Random(13).nextBytes(it) }
        Files.write(root.resolve("big.bin"), bytes)
        Files.write(root.resolve("part.bin"), bytes.copyOf(1_000_000)) // what a stopped paste left behind
        connectOrFail()
        val other = SshClientManager()
        try {
            assertTrue(other.connect(config()))
            val a = SftpClient(ssh)
            val b = SftpClient(other)
            val home = a.home()
            var first = -1L
            SftpClient.streamResuming(
                a, SftpClient.join(home, "big.bin"), b, SftpClient.join(home, "part.bin"), bytes.size.toLong(),
                onProgress = { if (first < 0) first = it }, resume = true, backoffMs = { 0L },
            )
            assertTrue("started at $first", first > 1_000_000L)
            assertTrue(bytes.contentEquals(Files.readAllBytes(root.resolve("part.bin"))))
            a.close(); b.close()
        } finally {
            other.shutdown()
        }
    }

    @Test fun execReportsTheRealExitStatusEvenWhenItFollowsTheOutput() = runBlocking {
        connectOrFail()
        val ok = ssh.execResult("true")
        assertEquals(0, ok.exitCode)
        assertTrue(ok.exitKnown)
        assertEquals(1, ssh.execResult("false").exitCode)
        val echo = ssh.execResult("echo up 30 days")
        assertEquals("up 30 days\n", echo.stdout)
        assertEquals(0, echo.exitCode)
    }

    @Test fun forwardsReportHowLongTheyHaveBeenIdle() = runBlocking {
        connectOrFail()
        assertEquals(null, ssh.forwardsIdleMs())
        val local = ServerSocket(0).use { it.localPort }
        ssh.addLocalForward(local, "127.0.0.1", port, requireToken = false)
        val opened = System.currentTimeMillis()
        assertTrue(ssh.forwardsIdleMs(opened + 5_000)!! >= 4_000)
        ssh.removeLocalForward(local)
        assertEquals(null, ssh.forwardsIdleMs())
    }

    @Test fun keepaliveAllowsAboutFortyFiveSilentSeconds() {
        assertEquals(9, keepaliveCountMax(5_000))
        assertEquals(3, keepaliveCountMax(15_000))
        assertEquals(3, keepaliveCountMax(60_000))
    }

    @Test fun idleSftpSessionClosesAndReopens() = runBlocking {
        connectOrFail()
        val sftp = SftpClient(ssh, idleMs = 200)
        try {
            val home = sftp.home()
            assertTrue(sftp.isOpen)
            kotlinx.coroutines.delay(1_000)
            assertFalse(sftp.isOpen)
            assertTrue(sftp.list(home).any { it.name == "hello.txt" })
            assertTrue(ssh.activeSession()?.isConnected == true)
        } finally {
            sftp.close()
        }
    }

    @Test fun sftpWithoutAConnectionFailsCleanly() {
        assertThrows(IllegalStateException::class.java) { runBlocking { SftpClient(ssh).home() } }
    }

    @Test fun wrongPasswordReportsAnErrorState() = runBlocking {
        assertFalse(ssh.connect(config(pw = "nope")))
        assertTrue(ssh.state.value is SshState.Error)
        assertEquals(null, ssh.activeSession())
    }

    @Test fun reconnectingBumpsTheGenerationSoScreensReset() = runBlocking {
        val before = ssh.generation
        connectOrFail()
        assertEquals(before + 1, ssh.generation)
        ssh.disconnect()
        assertEquals(null, ssh.activeSession())
    }
}
