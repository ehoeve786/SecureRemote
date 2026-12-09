package com.secrm.data

import com.secrm.core.security.EncryptedConfigStore
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
data class Snippet(val id: String, val name: String, val command: String)

/**
 * Reusable commands, kept in the encrypted config. In the terminal they are inserted, not run: the owner presses
 * Enter. MCP agents with exec access to a host can also run them there by name (ssh.run_snippet).
 */
class SnippetStore(store: EncryptedConfigStore) {
    private val items = StoredList(Snippet.serializer(), { store.get(KEY) }, { store.put(KEY, it) })

    fun list(): List<Snippet> = items.list()

    /** False, and nothing saved, when the stored snippets cannot be read or the store refused the save. */
    fun add(name: String, command: String) =
        items.update { it + Snippet(UUID.randomUUID().toString(), name.trim().take(60), command) }

    fun delete(id: String) = items.update { list -> list.filterNot { it.id == id } }

    private companion object { const val KEY = "snippets" }
}
