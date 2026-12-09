package com.secrm.data

import com.secrm.core.security.EncryptedConfigStore
import kotlinx.serialization.Serializable
import java.util.UUID

/**
 * A command the app runs on a saved host on a schedule. A health check is a job whose command exits non-zero
 * when something is wrong; the job notifies on a failure, or on every run if [notifyAlways].
 */
@Serializable
data class Job(
    val id: String,
    val name: String,
    val connection: String,
    val command: String,
    val intervalMinutes: Long,
    val notifyAlways: Boolean = false,
    val lastRun: Long = 0,
    val lastResult: String = "",
)

/** Writes return false, and change nothing, when the stored jobs cannot be read or the store refused the save. */
class JobStore(store: EncryptedConfigStore) {
    private val items = StoredList(Job.serializer(), { store.get(KEY) }, { store.put(KEY, it) })

    fun list(): List<Job> = items.list()

    fun add(name: String, connection: String, command: String, intervalMinutes: Long, notifyAlways: Boolean) =
        items.update { it + Job(UUID.randomUUID().toString(), name.trim().take(60), connection, command,
            intervalMinutes.coerceAtLeast(15), notifyAlways) }

    fun delete(id: String) = items.update { list -> list.filterNot { it.id == id } }

    /** Jobs name their host, so a renamed host takes its jobs with it. */
    fun renameConnection(from: String, to: String) =
        items.update { list -> list.map { if (it.connection == from) it.copy(connection = to) else it } }

    fun recordRun(id: String, at: Long, result: String) = items.update { list ->
        list.map { if (it.id == id) it.copy(lastRun = at, lastResult = result.take(300)) else it }
    }

    private companion object { const val KEY = "jobs" }
}
