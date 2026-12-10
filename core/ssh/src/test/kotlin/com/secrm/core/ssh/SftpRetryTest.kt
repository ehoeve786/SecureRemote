package com.secrm.core.ssh

import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.SftpException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class SftpRetryTest {
    private val now: (Int) -> Long = { 0L }

    @Test fun aLostConnectionIsRetriedUntilItWorks() = runBlocking {
        val retries = mutableListOf<Int>()
        val result = SftpClient.retrying(onRetry = { n, _ -> retries += n }, backoffMs = now) { n ->
            if (n < 2) throw IOException("SFTP session ended: connection reset by peer") else "done"
        }
        assertEquals("done", result)
        assertEquals(listOf(1, 2), retries)
    }

    @Test fun attemptsThatKeepMakingProgressAreRetriedPastAnyFixedCount() = runBlocking {
        var held = 0L
        var attempts = 0
        // Every attempt adds 10 bytes and is then cut; the 12th finishes.
        val result = SftpClient.retrying(held = { held }, size = 120, backoffMs = now) { n ->
            attempts++
            held += 10
            if (n < 11) throw IOException("connection reset by peer") else "done"
        }
        assertEquals("done", result)
        assertEquals(12, attempts)
    }

    @Test fun itGivesUpAfterThreeAttemptsInARowWithNoProgress() = runBlocking {
        var held = 0L
        var attempts = 0
        val err = runCatching {
            SftpClient.retrying(held = { held }, size = 100, backoffMs = now) {
                attempts++
                if (attempts <= 2) held += 30 // two attempts make progress, then nothing more arrives
                throw IOException("reset")
            }
        }.exceptionOrNull()
        assertTrue("got $err", err is TransferIncomplete)
        err as TransferIncomplete
        assertEquals(5, attempts)
        assertEquals(60L, err.held)
        assertEquals("Stopped at 60 B of 100 B after 5 tries: reset", err.message)
    }

    @Test fun progressResetsTheStallCount() = runBlocking {
        var held = 0L
        var attempts = 0
        // Two dry attempts, one with progress, two dry, one with progress, … never three dry in a row.
        val result = SftpClient.retrying(held = { held }, backoffMs = now) { n ->
            attempts++
            if (n % 3 == 2) held += 1
            if (n < 14) throw IOException("reset") else "done"
        }
        assertEquals("done", result)
        assertEquals(15, attempts)
    }

    @Test fun withoutAProgressProbeItStopsAfterThreeTries() = runBlocking {
        var attempts = 0
        val err = runCatching { SftpClient.retrying(backoffMs = now) { attempts++; throw IOException("reset") } }.exceptionOrNull()
        assertTrue(err is TransferIncomplete)
        assertEquals(3, attempts)
    }

    @Test fun backoffIsOneSecondAfterProgressAndCappedAtThirty() {
        assertEquals(1_000L, SftpClient.backoffMs(0))
        assertEquals(2_000L, SftpClient.backoffMs(1))
        assertEquals(4_000L, SftpClient.backoffMs(2))
        assertEquals(30_000L, SftpClient.backoffMs(5))
        assertEquals(30_000L, SftpClient.backoffMs(40))
    }

    @Test fun aMissingFileIsNotRetriedAndKeepsItsOwnError() = runBlocking {
        var attempts = 0
        val err = runCatching {
            SftpClient.retrying(backoffMs = now) { attempts++; throw SftpException(ChannelSftp.SSH_FX_NO_SUCH_FILE, "No such file") }
        }.exceptionOrNull()
        assertTrue(err is SftpException)
        assertEquals(1, attempts)
    }

    @Test fun cancelMissingFileAndPermissionAreNotRetried() {
        assertFalse(SftpClient.retryable(IOException(SftpClient.CANCELLED)))
        assertFalse(SftpClient.retryable(SftpException(ChannelSftp.SSH_FX_NO_SUCH_FILE, "No such file")))
        assertFalse(SftpClient.retryable(IOException("wrapped", SftpException(ChannelSftp.SSH_FX_PERMISSION_DENIED, "denied"))))
        assertTrue(SftpClient.retryable(SftpException(ChannelSftp.SSH_FX_FAILURE, "java.io.IOException: Pipe closed")))
        assertTrue(SftpClient.retryable(IOException("SFTP session ended: Tunnel read failed: connection reset by peer")))
    }

    @Test fun aCancelStopsRetrying() = runBlocking {
        var attempts = 0
        runCatching { SftpClient.retrying(shouldCancel = { attempts > 0 }, backoffMs = now) { attempts++; throw IOException("reset") } }
        assertEquals(1, attempts)
    }

    @Test fun aPhoneTransferThatStopsMovingIsBrokenOffSoItCanResume() = runBlocking {
        val client = SftpClient(SshClientManager())
        val released = java.util.concurrent.CountDownLatch(1)
        var stalls = 0
        val err = runCatching {
            client.stallGuard(1_500, onStall = { stalls++; released.countDown() }) { moved ->
                moved()
                // Blocks the way a JSch call on a stuck channel does, until the stall breaks it.
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { released.await() }
                "finished"
            }
        }.exceptionOrNull()
        assertEquals(1, stalls)
        assertEquals("no data moved for 1 s", err?.message)
        assertTrue("a stall is resumed, not given up on", SftpClient.retryable(err!!))
    }

    @Test fun aTransferThatKeepsMovingIsLeftAlone() = runBlocking {
        val client = SftpClient(SshClientManager())
        var stalls = 0
        val result = client.stallGuard(1_000, onStall = { stalls++ }) { moved ->
            repeat(15) { moved(); kotlinx.coroutines.delay(200) } // 3 s in all, never 1 s without bytes
            "finished"
        }
        assertEquals("finished", result)
        assertEquals(0, stalls)
    }
}
