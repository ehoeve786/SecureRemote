package com.secrm.core.tunnel

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * A private network (Tailscale or WireGuard) running in-process through the Go library, after
 * PocketPilot's NetworkProvider. The SSH client reaches it through [dial].
 */
abstract class Tunnel(context: Context, private val scope: CoroutineScope, key: String) {
    sealed interface State {
        data object Idle : State
        data object Starting : State
        /** Waiting for the owner to sign in at [url]. */
        data class NeedsAuth(val url: String) : State
        data class Up(val address: String, val name: String) : State
        data class Failed(val reason: String) : State
    }

    protected val prefs = context.getSharedPreferences("tunnel_$key", Context.MODE_PRIVATE)
    protected val mutableState = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = mutableState.asStateFlow()

    /** Whether the owner turned it on; survives restarts so [resume] can bring it back. */
    val enabled get() = prefs.getBoolean("enabled", false)

    /** Native calls run one at a time, in order, so a quick stop-then-start cannot interleave. */
    protected val native = Dispatchers.IO.limitedParallelism(1)
    private var poller: Job? = null

    /** Wakes the status poll early, e.g. when a screen showing the tunnel opens. */
    private val wake = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var closely = false

    /**
     * While a screen shows this tunnel's state, poll an Up tunnel every 5 s; otherwise every minute, since the
     * network callback restarts it after a network change anyway.
     */
    fun watchClosely(on: Boolean) {
        closely = on
        if (on) wake.trySend(Unit)
    }

    protected abstract fun startNative()
    protected abstract fun stopNative()
    protected abstract fun status(): String?
    protected abstract fun stateOf(status: JSONObject): State
    abstract fun logs(): String

    /** Opens a TCP connection through the tunnel (Tidegate's approach: no local proxy hop). */
    abstract fun dial(host: String, port: Int, timeoutMs: Int): com.secrm.gonet.gen.srnet.Conn

    fun resume() { if (enabled) start() }

    /** Connections using the tunnel while the owner has it off; it stops a minute after the last one. */
    private val users = TunnelUsers(this, scope, ON_DEMAND_GRACE_MS) { if (!enabled) halt() }

    /** The owner turns the tunnel on; it stays on, across restarts, until [stop]. */
    @Synchronized
    fun start() {
        prefs.edit().putBoolean("enabled", true).apply()
        bringUp()
    }

    /**
     * Brings the tunnel up for one connection without turning it on in Settings. Pair with [release] when the
     * connection ends. A tunnel the owner turned on is left as it is.
     */
    @Synchronized
    fun acquire() {
        users.acquire()
        bringUp()
        // A connect is waiting: poll at once rather than at the backed-off interval.
        if (state.value !is State.Up) wake.trySend(Unit)
    }

    fun release() = users.release()

    /**
     * Opens a connection for one SSH session: holds the tunnel ([acquire]), waits up to [upTimeoutMs] for it to
     * be Up, and dials. The caller [release]s once the connection is closed; on a throw this releases itself.
     */
    fun open(host: String, port: Int, timeoutMs: Int, upTimeoutMs: Long, notUp: () -> String): com.secrm.gonet.gen.srnet.Conn {
        acquire()
        try {
            runBlocking { withTimeoutOrNull(upTimeoutMs) { state.first { it is State.Up } } } ?: error(notUp())
            return dial(host, port, timeoutMs)
        } catch (e: Throwable) {
            release()
            throw e
        }
    }

    @Synchronized
    private fun bringUp() {
        if (poller?.isActive == true) return
        mutableState.value = State.Starting
        poller = scope.launch(native) {
            try {
                startNative()
            } catch (e: Throwable) {
                // Errors too: a missing native library is an UnsatisfiedLinkError. Skipped after stop(), which cancels this.
                if (isActive) mutableState.value = State.Failed(e.message ?: e.toString())
                return@launch
            }
            // Polls fast after a change and backs off while nothing changes, so an idle or waiting tunnel
            // does not wake the device every second. An Up tunnel nobody is looking at is polled once a minute.
            var wait = 1_000L
            while (isActive) {
                val next = status()?.let { runCatching { JSONObject(it) }.getOrNull() }?.let { stateOf(it) }
                if (next != null && next != mutableState.value) {
                    mutableState.value = next
                    wait = 1_000L
                } else {
                    val cap = when {
                        mutableState.value !is State.Up -> 30_000L
                        closely -> 5_000L
                        else -> 60_000L
                    }
                    wait = minOf(wait * 2, cap)
                }
                if (withTimeoutOrNull(wait) { wake.receive() } != null) wait = 1_000L
            }
        }
    }

    /**
     * Brings an enabled tunnel back up after the network under it changed: a tunnel can read as Up on a
     * network it no longer routes through. Does nothing if the owner has it off and it is not running for a
     * connection (or in its grace period after one).
     */
    @Synchronized
    fun restart() {
        if (!enabled && poller?.isActive != true) return
        // halt() queues the stop on the same serial dispatcher as the start that follows, so it runs first.
        halt()
        bringUp()
    }

    /** Stops but keeps the login or config. Connections using it end too. */
    @Synchronized
    fun stop() {
        prefs.edit().putBoolean("enabled", false).apply()
        halt()
    }

    @Synchronized
    private fun halt() {
        poller?.cancel()
        poller = null
        scope.launch(native) { runCatching { stopNative() } }
        mutableState.value = State.Idle
    }

    companion object {
        /** How long a tunnel brought up for connections stays up after the last one ends. */
        const val ON_DEMAND_GRACE_MS = 60_000L
    }
}
