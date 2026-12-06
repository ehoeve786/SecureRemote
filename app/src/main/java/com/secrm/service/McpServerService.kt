package com.secrm.service

import android.app.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.IBinder
import androidx.compose.runtime.snapshotFlow
import androidx.core.app.NotificationCompat
import com.secrm.R
import com.secrm.SecureRemoteApp
import com.secrm.core.server.http.McpAuth
import com.secrm.core.server.http.McpHttpServer
import android.util.Log
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** When the idle timeout is due. */
internal object IdleWatch {
    /** Milliseconds until a server last used at [lastActivity] has been idle [idleMinutes]; null when the timeout is off (0). */
    fun leftMs(idleMinutes: Int, lastActivity: Long, now: Long): Long? =
        if (idleMinutes <= 0) null else idleMinutes * 60_000L - (now - lastActivity)
}

class McpServerService : Service() {
    companion object {
        private const val TAG = "McpServerService"
        private val _running = MutableStateFlow(false)
        /** Whether the server is up; the settings screen shows this. */
        val running: StateFlow<Boolean> = _running.asStateFlow()
        private const val CHANNEL = "secrm_mcp"
        private const val NOTIF_ID = 7301
        private const val START = "start"
        private const val STOP = "stop"
        /** The owner started the server: it also comes back when the app next opens. */
        fun start(ctx: Context) {
            (ctx.applicationContext as SecureRemoteApp).mcp.chooseAutoStart(true)
            launch(ctx)
        }
        /** The owner stopped the server: it stays off until started again. Does not change start-on-boot. */
        fun stop(ctx: Context) {
            (ctx.applicationContext as SecureRemoteApp).mcp.chooseAutoStart(false)
            ctx.startService(Intent(ctx, McpServerService::class.java).setAction(STOP))
        }
        /** On app open: brings the server back only if Tailscale is on and the server was not stopped since. */
        fun resume(ctx: Context) {
            val app = ctx.applicationContext as SecureRemoteApp
            if (app.tailscale.enabled && app.mcp.autoStart && !_running.value) launch(ctx)
        }

        /**
         * Boot and app update. Uses [com.secrm.data.McpPrefs.startOnBoot], not [com.secrm.data.McpPrefs.autoStart],
         * so an idle stop or the owner's Stop does not keep the next boot from starting the server.
         * Swallows a refused foreground start (background limit, missing notification permission).
         */
        fun startFromBoot(ctx: Context) {
            val app = ctx.applicationContext as SecureRemoteApp
            val startOnBoot = app.mcp.startOnBoot
            val tailscaleOn = app.tailscale.enabled
            if (!BootStart.shouldLaunch(startOnBoot, tailscaleOn, _running.value)) {
                Log.i(TAG, "Not starting from boot (startOnBoot=$startOnBoot, tailscale=$tailscaleOn, running=${_running.value})")
                return
            }
            try {
                launch(ctx)
                Log.i(TAG, "Starting MCP server from boot")
            } catch (e: Exception) {
                Log.w(TAG, "Boot start refused: ${e.javaClass.simpleName}: ${e.message}")
            }
        }
        private fun launch(ctx: Context) {
            val i = Intent(ctx, McpServerService::class.java).setAction(START)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i)
            else ctx.startService(i)
        }

        private val lastActivity = AtomicLong(System.currentTimeMillis())

        /** Called on every tool call; the idle timer counts from the latest one. */
        fun noteActivity() = lastActivity.set(System.currentTimeMillis())
    }

    private var server: McpHttpServer? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var idleJob: Job? = null
    private var screenReceiverOn = false

    /** Stops the server when the screen turns off, if the owner chose that. */
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if ((application as SecureRemoteApp).mcp.lockOnScreenOff) stopAndQuit()
        }
    }

    override fun onStartCommand(i: Intent?, f: Int, s: Int): Int {
        when (i?.action) {
            // null: Android re-created the service (START_STICKY) after killing the process. Tailscale
            // resumes on its own then, so without this its proxy answers every agent with 502.
            // START is the owner, app-open resume, or boot. A refused foreground start (background
            // limit, notification permission) stops the service instead of crash-looping.
            START, null -> runCatching { startServer() }.onFailure {
                Log.w(TAG, "Start refused: ${it.javaClass.simpleName}: ${it.message}")
                stopSelf()
            }
            STOP -> { stopServer(); stopSelf() }
        }
        return START_STICKY
    }

    private fun startServer() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "MCP server", NotificationManager.IMPORTANCE_LOW)
            )
        }
        startForeground(NOTIF_ID, NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_secrm)
            .setContentTitle("Secure Remote Manager")
            .setContentText("MCP server and private network running")
            .setOngoing(true).build())

        if (server?.isRunning() == true) return
        val app = application as SecureRemoteApp
        val bearer = app.config.mcpBearerToken.takeIf { !it.isNullOrBlank() }
            ?: newSecret().also { app.config.mcpBearerToken = it }
        val local = app.config.mcpLocalToken.takeIf { !it.isNullOrBlank() }
            ?: newSecret().also { app.config.mcpLocalToken = it }

        // Read on every request, so a rotated token takes effect without a restart.
        // Names the client a remote bearer belongs to; null means it is not accepted.
        val identify: (String) -> String? = { presented ->
            val expected = app.config.mcpBearerToken.orEmpty()
            val agent = app.agents.match(presented)
            // "Claude" or "Grok", from the redirect URI the connection was paired with.
            val oauthClient = if (agent == null) app.oauth.clientOf(presented) else null
            when {
                agent != null -> agent
                oauthClient != null -> oauthClient
                expected.isNotEmpty() && MessageDigest.isEqual(presented.toByteArray(), expected.toByteArray()) -> "mcp"
                else -> null
            }
        }
        val started = McpHttpServer(
            dispatcher = app.dispatcher,
            // Only this node's own public name: the tailnet suffix would admit any other node on it.
            auth = McpAuth(
                localPort = 7823,
                remotePort = 7824,
                localToken = local,
                remoteAllowedHosts = {
                    (app.tailscale.state.value as? com.secrm.core.tunnel.Tunnel.State.Up)?.name?.let { setOf(it.lowercase()) }.orEmpty()
                },
                // Names every bearer it accepts, so it is the only remote check: one lookup per request.
                clientOf = identify,
            ),
            oauth = app.oauth
        )
        try {
            started.start()
        } catch (e: Exception) {
            // Typically a port already in use. Stop cleanly rather than crash the app.
            Log.e(TAG, "MCP server did not start: ${e.message}", e)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        server = started
        _running.value = true
        noteActivity()
        startIdleWatch()
        registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF))
        screenReceiverOn = true
    }

    /**
     * Sleeps until the idle deadline instead of checking each minute, and not at all when the timeout is off.
     * A tool call moves the deadline, so each wake-up works it out again; a changed setting restarts the wait.
     */
    private fun startIdleWatch() {
        idleJob?.cancel()
        val prefs = (application as SecureRemoteApp).mcp
        idleJob = scope.launch {
            snapshotFlow { prefs.idleMinutes }.collectLatest { idle ->
                while (true) {
                    val left = IdleWatch.leftMs(idle, lastActivity.get(), System.currentTimeMillis()) ?: return@collectLatest
                    if (left <= 0) {
                        Log.i(TAG, "MCP server idle for $idle min; stopping")
                        stopAndQuit()
                        return@collectLatest
                    }
                    delay(left)
                }
            }
        }
    }

    /** A stop the server made itself (idle or screen off). Boot start stays as the owner set it. */
    private fun stopAndQuit() {
        (application as SecureRemoteApp).mcp.chooseAutoStart(false)
        stopServer()
        stopSelf()
    }

    private fun newSecret() = ByteArray(32).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }

    private fun stopServer() {
        idleJob?.cancel(); idleJob = null
        if (screenReceiverOn) { runCatching { unregisterReceiver(screenOff) }; screenReceiverOn = false }
        server?.stop(); server = null
        _running.value = false
        // Otherwise an agent's port forwards would stay open after the owner turned MCP off.
        (application as SecureRemoteApp).mcpSessions.closeAll()
    }

    override fun onDestroy() { stopServer(); scope.cancel(); super.onDestroy() }
    override fun onBind(i: Intent?): IBinder? = null
}
