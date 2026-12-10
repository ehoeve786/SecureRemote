package com.secrm.core.tunnel

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Counts connections that use a tunnel without the owner having turned it on (jobs, plugin, MCP, a connect from
 * the Hosts screen). [onIdle] runs [graceMs] after the last one ends, so a burst of connects shares one start.
 * Every call holds [lock], the tunnel's own monitor, so a count change and a start or stop cannot interleave.
 */
class TunnelUsers(
    private val lock: Any,
    private val scope: CoroutineScope,
    private val graceMs: Long,
    private val onIdle: () -> Unit,
) {
    private var count = 0
    private var idleStop: Job? = null

    val inUse: Boolean get() = synchronized(lock) { count > 0 }

    fun acquire() = synchronized(lock) {
        count++
        idleStop?.cancel()
        idleStop = null
    }

    /** Extra calls (more releases than acquires) are ignored. */
    fun release() = synchronized(lock) {
        if (count == 0) return@synchronized
        if (--count > 0) return@synchronized
        idleStop = scope.launch {
            delay(graceMs)
            synchronized(lock) {
                // acquire() cancels this under the same lock, so a connect that came back in the meantime wins.
                if (!isActive || count > 0) return@synchronized
                idleStop = null
                onIdle()
            }
        }
    }
}
