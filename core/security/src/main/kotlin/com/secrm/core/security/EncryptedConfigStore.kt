package com.secrm.core.security

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

class EncryptedConfigStore(private val context: Context) {
    private var prefs: SharedPreferences? = openOrNull()

    /**
     * True when the Keystore key can no longer decrypt the store. Reads come back empty and writes
     * are dropped until the owner agrees to [resetStorage], so the app should prompt before saving.
     */
    val keystoreLost get() = prefs == null

    /** Deletes the unreadable store (credentials must be re-entered), then opens a fresh one. */
    @Synchronized
    fun resetStorage() {
        context.deleteSharedPreferences(FILE)
        prefs = openOrNull()
    }

    private fun openOrNull(): SharedPreferences? = try {
        val key = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(
            context, FILE, key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    } catch (e: Exception) {
        // Keystore or file damage of any kind: the same recovery as a lost key.
        Log.e(TAG, "Could not open the secure store: ${e.javaClass.simpleName}")
        null
    }

    private companion object {
        const val FILE = "secrm_secure_prefs"
        const val TAG = "EncryptedConfigStore"
    }

    /** Called for each write dropped because [keystoreLost], so the app can tell the owner it was not saved. */
    @Volatile var onWriteDropped: (() -> Unit)? = null

    /** False, and nothing stored, while [keystoreLost]. */
    fun put(k: String, v: String): Boolean {
        val p = prefs ?: return dropped()
        p.edit().putString(k, v).apply()
        return true
    }
    fun get(k: String): String? = prefs?.getString(k, null)
    /** False, and nothing removed, while [keystoreLost]. */
    fun remove(k: String): Boolean {
        val p = prefs ?: return dropped()
        p.edit().remove(k).apply()
        return true
    }

    private fun dropped(): Boolean {
        Log.w(TAG, "Write dropped: the secure store needs a reset")
        onWriteDropped?.invoke()
        return false
    }

    var sshConnectionsJson: String?
        get() = get("ssh.connections"); set(v) { put("ssh.connections", v ?: "") }
    /** Set once existing saved hosts have been reset to not readable over MCP. */
    var mcpReadDefaultMigrated: Boolean
        get() = get("mcp.read.migrated") == "1"; set(v) { put("mcp.read.migrated", if (v) "1" else "0") }
    /** Set once the removed Bitwarden integration's stored login and Keystore key have been deleted. */
    var bitwardenRemoved: Boolean
        get() = get("bw.removed") == "1"; set(v) { put("bw.removed", if (v) "1" else "0") }
    var mcpBearerToken: String?
        get() = get("mcp.tok"); set(v) { put("mcp.tok", v ?: "") }
    /** Token for the on-phone port. Its own secret, not derived from the remote bearer. */
    var mcpLocalToken: String?
        get() = get("mcp.local"); set(v) { put("mcp.local", v ?: "") }
}
