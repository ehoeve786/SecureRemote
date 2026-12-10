package com.secrm

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.util.Log
import com.secrm.core.domain.CallDispatcher
import com.secrm.core.domain.Session
import com.secrm.core.domain.ToolResult
import com.secrm.core.mcp.AuditEntry
import com.secrm.core.mcp.McpAuditLog
import com.secrm.core.security.EncryptedConfigStore
import com.secrm.core.ssh.SshClientManager
import com.secrm.core.ssh.tools.NamedCommand
import com.secrm.core.ssh.tools.SshTools
import com.secrm.core.tunnel.TailscaleTunnel
import com.secrm.core.tunnel.WireGuardTunnel
import com.secrm.core.tunnel.Tunnel
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import com.secrm.data.ConnectionRepository
import com.secrm.data.KeyRepository
import com.secrm.data.AgentTokens
import com.secrm.data.JobStore
import com.secrm.data.McpPrefs
import com.secrm.service.JobScheduling
import com.secrm.data.SnippetStore
import com.secrm.service.BootReceiver
import com.secrm.service.McpServerService
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class SecureRemoteApp : Application() {
    lateinit var config: EncryptedConfigStore; private set
    lateinit var tailscale: TailscaleTunnel; private set
    lateinit var wireguard: WireGuardTunnel; private set
    lateinit var audit: McpAuditLog; private set
    lateinit var dispatcher: CallDispatcher; private set
    lateinit var connections: ConnectionRepository; private set
    lateinit var keys: KeyRepository; private set
    lateinit var oauth: com.secrm.core.server.http.McpOAuth; private set
    lateinit var ui: com.secrm.data.UiPrefs; private set
    lateinit var mcp: McpPrefs; private set
    lateinit var agents: AgentTokens; private set
    lateinit var snippets: SnippetStore; private set
    lateinit var jobs: JobStore; private set
    /** MCP's pooled SSH sessions; closed, with their forwards, when MCP is stopped or a client is revoked. */
    lateinit var mcpSessions: com.secrm.core.ssh.tools.McpSessionPool; private set
    /** Counts saves dropped because the secure store needs a reset; [com.secrm.ui.KeystoreRecoveryPrompt] tells the owner. */
    val droppedWrites = MutableStateFlow(0)
    /** The connected hosts, each with its own shell and file browser. */
    val sessions by lazy { HostSessions(this) }

    /**
     * Every way a credential stops working goes through here, so each one also ends MCP's pooled SSH sessions and
     * their port forwards at once (they are shared, so other clients' forwards end too) instead of after 30 min idle.
     */
    fun revokeAgent(id: String) = revoking { agents.revoke(id) }
    fun disconnectAiClients() = revoking { oauth.revokeAll() }
    /** Replaces the static remote bearer and returns the new one. */
    fun rotateMcpBearer(): String = revoking { McpServerService.newSecret().also { config.mcpBearerToken = it; bearer = null } }

    // The static remote bearer, decrypted once instead of on every MCP request. Every change in this process
    // (rotate, reset, the service's first start) clears it.
    @Volatile private var bearer: String? = null
    val mcpBearer: String? get() = bearer ?: config.mcpBearerToken?.takeIf { it.isNotEmpty() }?.also { bearer = it }
    fun forgetMcpBearer() { bearer = null }
    /** Wipes the unreadable store (every token and grant with it). */
    fun resetStorage() = revoking {
        oauth.revokeAll()
        config.resetStorage()
        agents.reload()
        bearer = null
        // The tunnel's cached "has config" flag and key must go too; the saved config it refers to is gone.
        wireguard.forget()
    }

    private inline fun <T> revoking(block: () -> T): T = try { block() } finally { mcpSessions.closeAll() }

    /**
     * A new SSH client that goes through the private network when a connection asks for it. The connection brings
     * the tunnel up for as long as it lasts and waits (up to 30 s) for it; it does not turn the tunnel on in
     * Settings, so a job, plugin or MCP connect leaves a tunnel the owner turned off stopped afterwards.
     */
    fun newClient(): SshClientManager = SshClientManager().apply {
        proxy = { via ->
            val (t, name) = if (via == "wireguard") wireguard to "WireGuard" else tailscale to "Tailscale"
            com.secrm.data.TunnelProxy(release = t::release) { host, port, timeoutMs ->
                t.acquire()
                try {
                    runBlocking { withTimeoutOrNull(30_000) { t.state.first { it is Tunnel.State.Up } } }
                        ?: error("$name isn't connected. Check Settings → Private network.")
                    t.dial(host, port, if (timeoutMs > 0) timeoutMs else 30_000)
                } catch (e: Throwable) {
                    t.release()
                    throw e
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        org.connectbot.terminal.NativeLibraryFallback.dir = codeCacheDir
        config = EncryptedConfigStore(this).apply { onWriteDropped = { droppedWrites.update { it + 1 } } }
        ui = com.secrm.data.UiPrefs(this)
        mcp = McpPrefs(this)
        // Disabled in the manifest until the owner opts in, so boot does not start this process otherwise.
        runCatching { BootReceiver.setComponentEnabled(this, mcp.startOnBoot) }
            .onFailure { Log.w(TAG, "Boot receiver not updated: ${it.message}") }
        agents = AgentTokens(config)
        snippets = SnippetStore(config)
        jobs = JobStore(config)
        JobScheduling.sync(this, jobs.list())
        // Off the main thread: a partial download left for 7 days is not coming back.
        Thread { runCatching { com.secrm.ui.sftp.SftpController.prunePartials(cacheDir) } }.start()
        // Bitwarden was removed: drop its stored login and wrapped key. Once, not at every process start.
        if (!config.bitwardenRemoved) {
            listOf("bw.server", "bw.client_id", "bw.client_secret", "bw.user_key", "bw.device").forEach { config.remove(it) }
            runCatching { java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry("secrm_bitwarden") }
            config.bitwardenRemoved = true
        }
        val scope = MainScope()
        tailscale = TailscaleTunnel(this, scope, targetPort = 7824).apply {
            // The owner decides: a notification to start it, never a start on request.
            onMcpDown = { com.secrm.service.McpServerService.notifyStoppedButCalled(this@SecureRemoteApp) }
            resume()
        }
        wireguard = WireGuardTunnel(this, scope, { config.get("wg.config") },
            { it?.let { c -> config.put("wg.config", c) } ?: config.remove("wg.config") }).apply { resume() }
        audit = McpAuditLog(this)
        keys = KeyRepository(config)
        oauth = com.secrm.core.server.http.McpOAuth({ config.get("mcp.oauth") }, { config.put("mcp.oauth", it) })
        connections = ConnectionRepository(config, keys)
        dispatcher = CallDispatcher(object : CallDispatcher.AuditSink {
            override suspend fun record(
                s: Session, tool: String, args: JsonObject, result: ToolResult, durationNanos: Long
            ) {
                audit.record(AuditEntry(
                    ts = java.time.Instant.now().toString(),
                    tool = tool,
                    argsRedacted = redacted(args).toString(),
                    outcome = if (result.isError) "error" else "ok",
                    durationMs = durationNanos / 1_000_000,
                    client = s.clientLabel,
                ))
                McpServerService.noteActivity()
            }
        })
        mcpSessions = SshTools.register(
            dispatcher, connections, ::newClient,
            commands = { snippets.list().map { NamedCommand(it.name, it.command) } },
            // Public Download, so files fetched over MCP can be shared or attached from the phone.
            downloadDir = { java.io.File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS), "SecureRemote") },
            onDownloaded = { files -> android.media.MediaScannerConnection.scanFile(this, files.map { it.path }.toTypedArray(), null, null) },
        )
        watchNetwork()
    }

    /** A network change can leave a tunnel that reads as Up but routes nothing; restart both once the network is back. */
    private fun watchNetwork() {
        var lost = false
        getSystemService(ConnectivityManager::class.java)
            .registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onLost(network: Network) { lost = true }
                override fun onAvailable(network: Network) {
                    if (!lost) return
                    lost = false
                    tailscale.restart()
                    wireguard.restart()
                }
            })
    }

    /** Commands and secrets never reach the audit log; their length does, so the entry is still useful. */
    private fun redacted(args: JsonObject) = JsonObject(args.mapValues { (k, v) ->
        when {
            k in SECRET_ARGS -> JsonPrimitive("[redacted ${v.toString().length} chars]")
            // Snippet variables are values an agent passes in, often passwords. Keep their names, not their values.
            k == "variables" && v is JsonObject -> JsonObject(v.mapValues { (_, value) ->
                JsonPrimitive("[redacted ${value.toString().length} chars]")
            })
            else -> v
        }
    })

    private companion object {
        const val TAG = "SecureRemoteApp"
        val SECRET_ARGS = setOf("command", "password", "secret", "token", "passphrase")
    }
}
