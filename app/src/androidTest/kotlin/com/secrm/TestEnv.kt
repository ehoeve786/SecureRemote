package com.secrm

import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import com.secrm.core.ssh.SftpClient
import com.secrm.core.ssh.SshAuth
import com.secrm.core.ssh.SshClientManager
import com.secrm.core.ssh.tools.SavedConnection
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.HttpURLConnection
import java.net.URL

/**
 * The test hosts CI starts on the runner (see .github/workflows/build.yml, job `instrumented`), reached from the
 * emulator through 10.0.2.2. Host A is direct; host B goes through toxiproxy, so a test can cut its connections.
 * Values come from instrumentation arguments, with CI's defaults.
 */
object TestEnv {
    private val args: Bundle get() = InstrumentationRegistry.getArguments()
    private fun arg(k: String, d: String) = args.getString(k) ?: d

    val host get() = arg("sshHost", "10.0.2.2")
    val portA get() = arg("sshPortA", "2222").toInt()
    val portB get() = arg("sshPortB", "22230").toInt()
    val user get() = arg("sshUser", "tester")
    val password get() = arg("sshPassword", "secrm-test")
    private val toxiproxy get() = arg("toxiproxy", "http://10.0.2.2:8474")
    /** The toxiproxy proxy in front of host B. */
    const val PROXY_B = "sshB"

    val app: SecureRemoteApp
        get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as SecureRemoteApp

    /** The host key a host presents, as the owner would approve it. */
    fun hostKey(port: Int): String = runBlocking {
        val probe = SshClientManager()
        try { requireNotNull(probe.scanHostKey(host, port)) { "no host key from $host:$port" } } finally { probe.shutdown() }
    }

    /** A saved host with its key already trusted, so a connect shows no prompt. */
    fun savedHost(name: String, port: Int, mcp: Boolean = false) = SavedConnection(
        name = name, host = host, port = port, user = user, password = password,
        hostKey = hostKey(port), allowMcpExec = mcp, allowMcpRead = mcp,
    ).also { app.connections.upsert(it) }

    /** Connects [conn] the way the Hosts screen does and fails with the reason if it cannot. */
    fun connect(conn: SavedConnection) = runBlocking {
        val err = app.sessions.connect(conn, SshAuth.Password(password))
        check(err == null) { "connect ${conn.name} failed: $err" }
        requireNotNull(app.sessions.find(conn.name))
    }

    /** A direct SFTP client to a test host, for setting up and checking files outside the app's own sessions. */
    fun <T> sftp(port: Int, block: suspend (SftpClient) -> T): T = runBlocking {
        val ssh = SshClientManager()
        try {
            check(ssh.connect(com.secrm.core.ssh.SshConfig(host = host, port = port, username = user, auth = SshAuth.Password(password), hostKey = hostKey(port))))
            val c = SftpClient(ssh)
            try { block(c) } finally { c.close() }
        } finally { ssh.shutdown() }
    }

    /** Adds a toxiproxy toxic that cuts each connection to host B after [bytes] bytes downstream. */
    fun cutHostBAfter(bytes: Long) = http("POST", "/proxies/$PROXY_B/toxics",
        """{"name":"cut","type":"limit_data","stream":"upstream","attributes":{"bytes":$bytes}}""")

    fun healHostB() = runCatching { http("DELETE", "/proxies/$PROXY_B/toxics/cut", null) }

    private fun http(method: String, path: String, body: String?): Int {
        val c = URL(toxiproxy + path).openConnection() as HttpURLConnection
        c.requestMethod = method
        if (body != null) { c.doOutput = true; c.setRequestProperty("Content-Type", "application/json"); c.outputStream.use { it.write(body.toByteArray()) } }
        return c.responseCode.also { c.disconnect() }
    }

    /** Waits up to [timeoutMs] for [cond], polling. */
    fun waitFor(what: String, timeoutMs: Long = 30_000, cond: () -> Boolean) = runBlocking {
        runCatching { withTimeout(timeoutMs) { while (!cond()) delay(100) } }
            .onFailure { throw AssertionError("timed out waiting for $what") }
    }

    /** Clears saved hosts, jobs and snippets, so each test starts from an empty store. */
    fun clearStore() {
        app.connections.list().forEach { app.sessions.close(it.name); app.connections.delete(it.name) }
        app.jobs.list().forEach { app.jobs.delete(it.id) }
        app.snippets.list().forEach { app.snippets.delete(it.id) }
    }
}
