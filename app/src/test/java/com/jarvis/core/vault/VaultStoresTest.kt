package com.jarvis.core.vault

import com.jarvis.core.agent.AliasKeyValueBackend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class VaultFakeBackend : AliasKeyValueBackend {
    private val map = LinkedHashMap<String, String>()
    override fun getAllEntries(): Map<String, String> = map.toMap()
    override fun putString(key: String, value: String) { map[key] = value }
    override fun removeKey(key: String) { map.remove(key) }
}

class VaultStoresTest {
    @Test
    fun notesPersistSearchAndDelete() {
        val backend = VaultFakeBackend()
        val notes = NotesStore(backend, nowMs = { 1000L })
        val added = notes.add("Buy coffee beans and oats", title = "Groceries")
        assertNotNull(added)
        assertEquals(1, NotesStore(backend).list().size)
        assertEquals(1, notes.search("coffee").size)
        assertTrue(notes.delete(added!!.id))
        assertEquals(0, NotesStore(backend).list().size)
    }

    @Test
    fun memoryUpsertsAndBuildsContext() {
        val backend = VaultFakeBackend()
        val notes = NotesStore(backend)
        val mem = MemoryStore(backend, nowMs = { 2000L })
        notes.add("Bike insurance renews next Friday")
        mem.remember("coffee", "black americano", MemoryCategory.PREFERENCE)
        mem.remember("coffee", "filter coffee", MemoryCategory.PREFERENCE)

        assertEquals(1, mem.list().size)
        assertEquals("filter coffee", mem.list().first().value)
        val ctx = mem.buildPromptContext("what coffee do I like", notes)
        assertTrue(ctx.contains("filter coffee"))
    }

    @Test
    fun commitmentsDeduplicateAndUpdateStatus() {
        val backend = VaultFakeBackend()
        val store = CommitmentStore(backend, nowMs = { 3000L })
        val a = store.add("Call Mumma at 7 pm")
        val dup = store.add("call mumma at 7 pm")
        assertEquals(a!!.id, dup!!.id)
        assertEquals(1, store.pending().size)

        store.updateStatus(a.id, CommitmentStatus.ADDED)
        assertEquals(0, store.pending().size)
        assertEquals(CommitmentStatus.ADDED, CommitmentStore(backend).list().first().status)
    }
}
