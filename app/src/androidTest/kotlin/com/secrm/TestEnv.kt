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
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.printToLog
import androidx.compose.ui.test.performScrollToNode
import java.io.ByteArrayOutputStream
import java.net.Socket
import java.net.URI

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
    fun <T> sftp(port: Int, block: suspend (SftpClient) -> T): T = ssh(port) {
        val c = SftpClient(it)
        try { block(c) } finally { c.close() }
    }

    /** A direct SSH client to a test host, signed in with [auth]. */
    fun <T> ssh(port: Int, auth: SshAuth = SshAuth.Password(password), block: suspend (SshClientManager) -> T): T = runBlocking {
        val ssh = SshClientManager()
        try {
            check(ssh.connect(com.secrm.core.ssh.SshConfig(host = host, port = port, username = user, auth = auth, hostKey = hostKey(port)))) {
                "sign-in to $host:$port failed: ${ssh.recentLog().take(800)}"
            }
            block(ssh)
        } finally { ssh.shutdown() }
    }

    /** Adds a toxiproxy toxic that cuts each connection to host B after [bytes] bytes downstream. */
    fun cutHostBAfter(bytes: Long) = http("POST", "/proxies/$PROXY_B/toxics",
        """{"name":"cut","type":"limit_data","stream":"upstream","attributes":{"bytes":$bytes}}""")

    fun healHostB() = runCatching { http("DELETE", "/proxies/$PROXY_B/toxics/cut", null) }

    private fun http(method: String, path: String, body: String?): Int {
        val u = URI(toxiproxy)
        return rawHttp(u.host, u.port, method, path, body).first
    }

    /**
     * One HTTP/1.1 request over a plain socket; returns status and body. The app forbids cleartext HTTP
     * (`usesCleartextTraffic="false"`), and that policy also covers HttpURLConnection in this test process.
     */
    fun rawHttp(host: String, port: Int, method: String, path: String, body: String?, headers: Map<String, String> = emptyMap()): Pair<Int, String> =
        Socket(host, port).use { s ->
            s.soTimeout = 30_000
            val bytes = body?.toByteArray() ?: ByteArray(0)
            val head = buildString {
                append("$method $path HTTP/1.1\r\nHost: $host:$port\r\nConnection: close\r\n")
                if (body != null) append("Content-Type: application/json\r\n")
                append("Content-Length: ${bytes.size}\r\n")
                headers.forEach { (k, v) -> append("$k: $v\r\n") }
                append("\r\n")
            }
            s.getOutputStream().apply { write(head.toByteArray()); write(bytes); flush() }
            val all = ByteArrayOutputStream().also { s.getInputStream().copyTo(it) }.toString(Charsets.UTF_8.name())
            val split = all.indexOf("\r\n\r\n").takeIf { it >= 0 } ?: error("no HTTP response from $host:$port$path")
            val status = all.substringBefore("\r\n").split(' ')[1].toInt()
            var payload = all.substring(split + 4)
            if (all.substring(0, split).contains("Transfer-Encoding: chunked", ignoreCase = true)) payload = unchunk(payload)
            status to payload
        }

    private fun unchunk(s: String): String = buildString {
        var i = 0
        while (i < s.length) {
            val eol = s.indexOf("\r\n", i).takeIf { it >= 0 } ?: break
            val n = s.substring(i, eol).substringBefore(';').trim().toInt(16)
            if (n == 0) break
            append(s, eol + 2, eol + 2 + n)
            i = eol + 2 + n + 2
        }
    }

    /**
     * Clicks the control showing [text]. Text inside a button can be missing from the merged tree (it then shows only
     * in the unmerged one); a tap on the text still lands on its button.
     */
    fun ComposeTestRule.clickText(text: String) {
        val m = androidx.compose.ui.test.hasText(text)
        val merged = onAllNodes(m).fetchSemanticsNodes().isNotEmpty()
        val target = if (merged) reveal(m) else onAllNodes(m, useUnmergedTree = true)[0]
        target.performClick()
    }

    /** Logs every compose root's semantics tree (tag SEMANTICS) so a failed run shows what was on screen. */
    fun ComposeTestRule.dumpTree(why: String) {
        android.util.Log.e("SEMANTICS", "== $why")
        val roots = onAllNodes(androidx.compose.ui.test.isRoot(), useUnmergedTree = true)
        for (i in 0 until runCatching { roots.fetchSemanticsNodes().size }.getOrDefault(0)) {
            runCatching { roots[i].printToLog("SEMANTICS") }
        }
    }

    /** A rule that dumps the screen's semantics when a test fails; put it after the compose rule. */
    fun dumpOnFailure(rule: () -> ComposeTestRule) = object : org.junit.rules.TestWatcher() {
        override fun failed(e: Throwable?, d: org.junit.runner.Description) { runCatching { rule().dumpTree("${d.methodName}: ${e?.message?.take(200)}") } }
    }

    /**
     * Brings the node matching [m] on screen and returns it. Lazy lists (Settings) do not compose items below the
     * fold, so plain performScrollTo cannot find them; the scrollable container is asked to scroll to it first.
     */
    fun ComposeTestRule.reveal(m: SemanticsMatcher): SemanticsNodeInteraction {
        if (onAllNodes(m).fetchSemanticsNodes().isEmpty()) {
            val lists = onAllNodes(hasScrollToNodeAction()).fetchSemanticsNodes().size
            for (i in 0 until lists) {
                if (runCatching { onAllNodes(hasScrollToNodeAction())[i].performScrollToNode(m) }.isSuccess) break
            }
        }
        return onNode(m).also { runCatching { it.performScrollTo() } }
    }

    /** Waits up to [timeoutMs] for [cond], polling. */
    fun waitFor(what: String, timeoutMs: Long = 30_000, cond: () -> Boolean) = runBlocking {
        // A condition that throws (a probe connection refused, say) is polled again; only the deadline ends the wait,
        // and the last error is reported with it.
        var last: Throwable? = null
        val met = withTimeoutOrNull(timeoutMs) {
            while (!runCatching(cond).onFailure { last = it }.getOrDefault(false)) delay(100)
            true
        }
        if (met == null) throw AssertionError("timed out waiting for $what" + (last?.let { "; last error: $it" } ?: ""), last)
    }

    /**
     * Clears the store before the compose rule starts the activity (give it a lower order), so the screens load an
     * empty store instead of showing hosts a previous test left.
     */
    fun cleanStoreRule() = object : org.junit.rules.ExternalResource() {
        override fun before() = clearStore()
    }

    /** Hides the soft keyboard: the terminal hides its toolbar (Snippets, Ports) while the keyboard is up. */
    fun hideKeyboard(activity: android.app.Activity) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            androidx.core.view.WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                .hide(androidx.core.view.WindowInsetsCompat.Type.ime())
        }
    }

    /** Clears saved hosts, keys, jobs and snippets, so each test starts from an empty store. */
    fun clearStore() {
        app.connections.list().forEach { app.sessions.close(it.name); app.connections.delete(it.name) }
        app.keys.list().forEach { app.keys.delete(it.id) }
        app.jobs.list().forEach { app.jobs.delete(it.id) }
        app.snippets.list().forEach { app.snippets.delete(it.id) }
    }
}
