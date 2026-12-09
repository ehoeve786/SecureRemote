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

    @Test fun itGivesUpAfterTheLastTry() = runBlocking {
        var attempts = 0
        val err = runCatching {
            SftpClient.retrying(tries = 3, backoffMs = now) { attempts++; throw IOException("reset") }
        }.exceptionOrNull()
        assertEquals("reset", err?.message)
        assertEquals(3, attempts)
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
}
