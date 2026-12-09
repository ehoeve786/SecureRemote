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

    @Test fun aCopyThatStopsMovingIsBrokenOffInsteadOfHanging() = runBlocking {
        val released = java.util.concurrent.CountDownLatch(1)
        var stalls = 0
        val started = System.nanoTime()
        val err = runCatching {
            SftpClient.pipe(
                // Writes a little, then blocks the way a JSch call on a stuck channel does, until the stall breaks it.
                produce = { out -> out.write(ByteArray(1024)); out.flush(); released.await() },
                consume = { input -> input.readBytes() },
                stallMs = 1_500,
                onStall = { stalls++; released.countDown() },
            )
        }.exceptionOrNull()
        val tookMs = (System.nanoTime() - started) / 1_000_000
        assertEquals(1, stalls)
        assertTrue("took $tookMs ms", tookMs in 1_400..10_000)
        assertTrue("got ${err?.message}", err is SftpStreamException && err.message!!.contains("no data moved for 1 s"))
    }
}
