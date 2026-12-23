package com.jarvis.core.vault

import com.jarvis.core.agent.AliasKeyValueBackend
import com.jarvis.core.notifications.InboxDraft
import com.jarvis.core.notifications.NotificationInboxStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class McpFakeBackend : AliasKeyValueBackend {
    private val map = LinkedHashMap<String, String>()
    override fun getAllEntries(): Map<String, String> = map.toMap()
    override fun putString(key: String, value: String) { map[key] = value }
    override fun removeKey(key: String) { map.remove(key) }
}

class LocalMcpRegistryTest {
    @Test
    fun dispatchesNotesMemoryCommitmentsCalendarAndInboxTools() {
        val backend = McpFakeBackend()
        val inbox = NotificationInboxStore(backend)
        inbox.upsertDraft(
            InboxDraft("d1", "com.whatsapp", "WhatsApp", "Mumma", "", "Reached?", "Yes reached!", 10L, true, true)
        )
        var calendarTitle = ""
        var repliedId = ""
        val registry = LocalMcpRegistry(
            notesStore = NotesStore(backend),
            memoryStore = MemoryStore(backend),
            commitmentStore = CommitmentStore(backend),
            inboxStore = inbox,
            onCreateCalendarEvent = { title, _, _ -> calendarTitle = title; true },
            onSendInboxReply = { id, _ -> repliedId = id; true }
        )

        assertTrue(registry.listToolsJson().contains("calendar_create_event"))
        assertTrue(registry.callTool("notes_add", """{"content":"Read chapter 4"}""").ok)
        assertTrue(registry.callTool("memory_remember", """{"key":"city","value":"Belgaum"}""").ok)
        assertTrue(registry.callTool("commitments_add", """{"title":"Pay rent"}""").ok)
        assertTrue(registry.callTool("calendar_create_event", """{"title":"Sync with Raj"}""").ok)
        assertEquals("Sync with Raj", calendarTitle)

        val listRes = registry.callTool("inbox_list")
        assertTrue(listRes.ok && listRes.json.contains("Mumma"))

        val replyRes = registry.callTool("inbox_reply", """{"id":"d1","reply":"On my way"}""")
        assertTrue(replyRes.ok)
        assertEquals("d1", repliedId)

        assertFalse(registry.callTool("unknown_tool").ok)
    }
}
