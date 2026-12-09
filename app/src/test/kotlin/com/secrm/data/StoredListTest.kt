package com.secrm.data

import kotlinx.serialization.builtins.serializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StoredListTest {
    private var stored: String? = null
    private var accept = true
    private val items = StoredList(String.serializer(), { stored }, { v -> accept.also { if (it) stored = v } })

    @Test fun addsToAnEmptyStore() {
        assertTrue(items.update { it + "a" })
        assertEquals(listOf("a"), items.list())
    }

    @Test fun anUnreadableValueIsKeptNotReplaced() {
        stored = "{corrupt"
        assertNull(items.strict())
        assertEquals(emptyList<String>(), items.list())
        assertFalse(items.update { it + "new" })
        assertEquals("{corrupt", stored)
    }

    @Test fun aRefusedWriteReportsFailure() {
        accept = false
        assertFalse(items.update { it + "a" })
        assertNull(stored)
    }

    @Test fun anUnchangedListIsNotRewritten() {
        stored = "[\"a\"]"
        accept = false
        assertTrue(items.update { it })
    }
}
