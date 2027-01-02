package com.secrm.plugin

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap

private const val CR = '\r'.code.toByte()
private const val LF = '\n'.code.toByte()
private val RED = "\u001b[31m".toByteArray()
private val RESET = "\u001b[0m".toByteArray()
/** Rough memory a chunk costs besides its bytes, so a command printing single characters stays near the limit too. */
private const val CHUNK_OVERHEAD = 32
private val TRUNCATED_NOTE = "\r\n[earlier output dropped]\r\n".toByteArray()

/**
 * A running plugin command's output, for live terminals to read. Keeps the latest [maxBytes], so a terminal opened
 * late, or opened again after it was closed, starts from there; older output is dropped. [finish] ends it.
 */
class LiveOutput(private val maxBytes: Int = 1 shl 20) {
    // All guarded by [lock]. [first] is the number of chunks dropped so far, so chunk n is chunks[n - first].
    private val lock = Object()
    private val chunks = ArrayDeque<ByteArray>()
    private var first = 0L
    private var bytes = 0
    private var done = false

    /** Where the command's output goes: LF becomes CRLF for the terminal, and [red] shows it in red. */
    fun sink(red: Boolean): OutputStream = object : OutputStream() {
        /** Whether the last byte written was a CR, which may be the one before an LF in the next chunk. */
        private var lastCr = false

        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (len <= 0) return
            val o = ByteArrayOutputStream(len + 16)
            if (red) o.write(RED)
            for (i in off until off + len) {
                val afterCr = if (i == off) lastCr else b[i - 1] == CR
                if (b[i] == LF && !afterCr) o.write(CR.toInt())
                o.write(b[i].toInt())
            }
            lastCr = b[off + len - 1] == CR
            if (red) o.write(RESET)
            add(o.toByteArray())
        }
    }

    private fun add(chunk: ByteArray) = synchronized(lock) {
        chunks.addLast(chunk)
        bytes += chunk.size + CHUNK_OVERHEAD
        // The newest chunk always stays, even if it alone is over the limit.
        while (bytes > maxBytes && chunks.size > 1) { bytes -= chunks.removeFirst().size + CHUNK_OVERHEAD; first++ }
        lock.notifyAll()
    }

    /** Ends the output: each reader stops once it has read everything kept. */
    fun finish() = synchronized(lock) { done = true; lock.notifyAll() }

    /** Reads from the oldest output kept, then waits for more until [finish]. Each reader is independent. */
    fun reader(): InputStream = object : InputStream() {
        private var next = 0L
        private var current = ByteArray(0)
        private var pos = 0
        private var closed = false // guarded by [lock]

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (pos >= current.size) { current = take() ?: return -1; pos = 0 }
            val n = minOf(len, current.size - pos)
            System.arraycopy(current, pos, b, off, n)
            pos += n
            return n
        }

        private fun take(): ByteArray? = synchronized(lock) {
            if (next < first) { next = first; return TRUNCATED_NOTE }
            while (!closed && !done && next - first >= chunks.size) lock.wait()
            if (closed || next - first >= chunks.size) null else chunks[(next++ - first).toInt()]
        }

        /** Also ends a read that is waiting for output. */
        override fun close() = synchronized(lock) { closed = true; lock.notifyAll() }
    }
}

/** Live outputs of the commands running now, by id, so a terminal screen can find its one. */
object LiveCommands {
    private val running = ConcurrentHashMap<String, LiveOutput>()

    fun add(id: String, output: LiveOutput) { running[id] = output }

    fun find(id: String): LiveOutput? = running[id]

    fun remove(id: String) { running.remove(id) }
}
