package com.secrm.service

import com.secrm.core.domain.randomHex
import com.secrm.core.domain.constantTimeEquals
import com.secrm.core.domain.sha256Hex
import android.app.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.IBinder
import androidx.compose.runtime.snapshotFlow
import androidx.core.app.NotificationCompat
import com.secrm.R
import com.secrm.SecureRemoteApp
import com.secrm.core.server.http.McpAuth
import com.secrm.core.server.http.McpHttpServer
import android.util.Log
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
        /** MainActivity action: the owner tapped "Start" on [notifyStoppedButCalled]'s notification. */
        const val ACTION_START_FROM_NOTICE = "com.secrm.action.START_MCP"
        private const val CALLED_CHANNEL = "secrm_mcp_called"
        private const val CALLED_NOTIF_ID = 7302

        /**
         * A client reached Funnel while the server was stopped; the proxy answered 503. Tells the owner, who can tap to
         * start it (the owner's Start, through MainActivity). Never starts the server itself. Go rate-limits the calls.
         */
        fun notifyStoppedButCalled(ctx: Context) {
            if (_running.value) return
            val nm = ctx.getSystemService(NotificationManager::class.java)
            if (!nm.areNotificationsEnabled()) return
            ctx.ensureChannel(CALLED_CHANNEL, "AI client tried to connect", NotificationManager.IMPORTANCE_DEFAULT)
            val open = Intent(ctx, com.secrm.MainActivity::class.java)
                .setAction(ACTION_START_FROM_NOTICE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val tap = PendingIntent.getActivity(ctx, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            nm.notify(CALLED_NOTIF_ID, NotificationCompat.Builder(ctx, CALLED_CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_secrm)
                .setContentTitle("An AI client tried to connect")
                .setContentText("The MCP server is stopped. Tap to start it.")
                .setContentIntent(tap).setAutoCancel(true).build())
        }

        /** Clears the "tried to connect" notice, once the server runs again. */
        internal fun clearCalledNotice(ctx: Context) =
            ctx.getSystemService(NotificationManager::class.java).cancel(CALLED_NOTIF_ID)

        private fun launch(ctx: Context) {
            val i = Intent(ctx, McpServerService::class.java).setAction(START)
            ctx.startForegroundService(i)
        }

        private val lastActivity = AtomicLong(System.currentTimeMillis())

        /** A new MCP bearer: 32 random bytes as hex. First start and the owner's Rotate both use it. */
        fun newSecret(): String = randomHex(32)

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
        clearCalledNotice(this)
        ensureChannel(CHANNEL, "MCP server", NotificationManager.IMPORTANCE_LOW)
        startForeground(NOTIF_ID, NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_secrm)
            .setContentTitle("Secure Remote Manager")
            .setContentText("MCP server and private network running")
            .setOngoing(true).build())

        if (server?.isRunning() == true) return
        val app = application as SecureRemoteApp
        app.config.mcpBearerToken.takeIf { !it.isNullOrBlank() }
            ?: newSecret().also { app.config.mcpBearerToken = it; app.forgetMcpBearer() }
        val local = app.config.mcpLocalToken.takeIf { !it.isNullOrBlank() }
            ?: newSecret().also { app.config.mcpLocalToken = it }

        // Checked on every request against in-memory copies that rotate and revoke update, so a change takes effect
        // without a restart. Names the client a remote bearer belongs to; null means it is not accepted.
        // An agent token's label, then "Claude" or "Grok" from the OAuth pairing, then "mcp" for the static bearer.
        // The bearer is hashed once for both hash lookups.
        val identify: (String) -> String? = { presented ->
            val h = sha256Hex(presented)
            app.agents.matchHash(h) ?: app.oauth.clientOfHash(h)
                ?: "mcp".takeIf { app.mcpBearer?.let { constantTimeEquals(presented, it) } == true }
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
