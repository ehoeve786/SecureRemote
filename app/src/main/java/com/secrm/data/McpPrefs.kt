package com.secrm.data

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * When the MCP server stops by itself, and whether a boot brings it back.
 * Compose state, so the settings screen updates as the values change.
 */
class McpPrefs internal constructor(private val store: Store) {
    constructor(context: Context) : this(PrefsStore(context.getSharedPreferences(FILE, Context.MODE_PRIVATE)))

    /** Minutes with no tool call before the server stops; 0 means never. */
    var idleMinutes by mutableStateOf(store.getInt(IDLE_MINUTES, 30))
        private set
    /** Stop the server as soon as the screen turns off. */
    var lockOnScreenOff by mutableStateOf(store.getBoolean(LOCK_ON_SCREEN_OFF, false))
        private set

    /**
     * Whether the server should come back when the app opens: set when the owner starts it, cleared when the owner
     * stops it or it stops itself (idle or screen off), so those stops last. On by default, as before this existed.
     * Does not affect [startOnBoot].
     */
    val autoStart: Boolean get() = store.getBoolean(AUTO_START, true)
    fun chooseAutoStart(on: Boolean) { store.putBoolean(AUTO_START, on) }

    /**
     * Start again after the phone boots and after an app update. Off until the owner turns it on.
     * Idle timeout, screen-off, and the owner's Stop do not clear it.
     */
    var startOnBoot by mutableStateOf(store.getBoolean(START_ON_BOOT, false))
        private set

    fun chooseStartOnBoot(on: Boolean) {
        startOnBoot = on
        store.putBoolean(START_ON_BOOT, on)
    }

    fun chooseIdleMinutes(m: Int) { idleMinutes = m; store.putInt(IDLE_MINUTES, m) }
    fun chooseLockOnScreenOff(on: Boolean) { lockOnScreenOff = on; store.putBoolean(LOCK_ON_SCREEN_OFF, on) }

    /** Plain preference reads and writes. SharedPreferences in the app; memory in unit tests. */
    internal interface Store {
        fun getBoolean(key: String, def: Boolean): Boolean
        fun getInt(key: String, def: Int): Int
        fun putBoolean(key: String, value: Boolean)
        fun putInt(key: String, value: Int)
    }

    private class PrefsStore(private val p: SharedPreferences) : Store {
        override fun getBoolean(key: String, def: Boolean) = p.getBoolean(key, def)
        override fun getInt(key: String, def: Int) = p.getInt(key, def)
        override fun putBoolean(key: String, value: Boolean) { p.edit().putBoolean(key, value).apply() }
        override fun putInt(key: String, value: Int) { p.edit().putInt(key, value).apply() }
    }

    private companion object {
        const val FILE = "mcp"
        const val IDLE_MINUTES = "idle_minutes"
        const val LOCK_ON_SCREEN_OFF = "lock_on_screen_off"
        const val AUTO_START = "auto_start"
        const val START_ON_BOOT = "start_on_boot"
    }
}
