package com.secrm.data

import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * A JSON list kept under one store key. [list] is lenient, for display; [update] starts from a strict read, so a
 * stored value that cannot be parsed is kept as it is instead of being replaced by a list holding only the change.
 */
internal class StoredList<T>(
    serializer: KSerializer<T>,
    private val read: () -> String?,
    /** False when the store refused the write (see EncryptedConfigStore.put). */
    private val write: (String) -> Boolean,
) {
    private val ser = ListSerializer(serializer)

    fun list(): List<T> = strict().orEmpty()

    /** The stored items; empty when nothing is stored, null when something is stored but cannot be read. */
    fun strict(): List<T>? {
        val raw = read()
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString(ser, raw) }.getOrNull()
    }

    /** Saves [change] applied to the stored items. False, with nothing written, if they cannot be read or the store refused. */
    @Synchronized
    fun update(change: (List<T>) -> List<T>): Boolean {
        val current = strict() ?: return false
        val next = change(current)
        return next == current || write(json.encodeToString(ser, next))
    }

    private companion object { val json = Json { ignoreUnknownKeys = true } }
}
