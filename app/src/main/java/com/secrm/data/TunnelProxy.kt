package com.secrm.data

import com.jcraft.jsch.Proxy
import com.jcraft.jsch.SocketFactory
import com.secrm.gonet.gen.srnet.Conn
import java.io.InputStream
import java.io.OutputStream

/**
 * JSch [Proxy] over a tunnel connection opened in Go, after Tidegate's TunnelProxy. [dial] holds the tunnel for
 * this connection (and lets go itself if it throws); [release] runs once, when JSch closes the proxy.
 */
class TunnelProxy(
    private val release: () -> Unit = {},
    private val dial: (String, Int, Int) -> Conn,
) : Proxy {
    private var conn: Conn? = null
    private val held = java.util.concurrent.atomic.AtomicBoolean(false)

    override fun connect(factory: SocketFactory?, host: String, port: Int, timeout: Int) {
        conn = dial(host, port, timeout)
        held.set(true)
    }
    override fun getSocket(): java.net.Socket? = null
    override fun close() {
        runCatching { conn?.close() }
        if (held.getAndSet(false)) release()
    }

    override fun getInputStream(): InputStream = object : InputStream() {
        private var buf = ByteArray(0)
        private var pos = 0
        override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 0xff }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos >= buf.size) {
                buf = try {
                    conn!!.read(maxOf(len, 8192).toLong())
                } catch (e: Exception) {
                    // Go returns io.EOF (as an exception) when the connection ends. Anything else is a tunnel failure:
                    // passed on, so JSch logs why the session ended instead of seeing a clean end of stream.
                    if (e.message?.trim() == "EOF") return -1
                    throw java.io.IOException("Tunnel read failed: ${e.message ?: e}", e)
                } ?: return -1
                pos = 0
            }
            val n = minOf(len, buf.size - pos)
            System.arraycopy(buf, pos, b, off, n)
            pos += n
            return n
        }
    }

    override fun getOutputStream(): OutputStream = object : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, off: Int, len: Int) = conn!!.write(b.copyOfRange(off, off + len))
    }
}
