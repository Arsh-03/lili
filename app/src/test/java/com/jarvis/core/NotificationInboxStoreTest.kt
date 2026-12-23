package com.jarvis.core

import com.jarvis.core.agent.AliasKeyValueBackend
import com.jarvis.core.notifications.InboxDraft
import com.jarvis.core.notifications.NotificationInboxStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class NotificationInboxStoreTest {
    private class FakeBackend : AliasKeyValueBackend {
        val data = LinkedHashMap<String, String>()
        override fun getAllEntries(): Map<String, String> = data.toMap()
        override fun putString(key: String, value: String) { data[key] = value }
        override fun removeKey(key: String) { data.remove(key) }
    }

    @Test
    fun managesDraftLifecycleAndPersistsVipConfig() {
        val backend = FakeBackend()
        val store = NotificationInboxStore(backend)

        val d = InboxDraft(
            id = "wa:mumma",
            packageName = "com.whatsapp",
            appLabel = "WhatsApp",
            sender = "Mumma",
            groupName = "",
            incomingText = "Come home",
            draftReply = "On my way!",
            timestampMs = 100L,
            isVip = true,
            canDirectReply = true
        )
        store.upsertDraft(d)
        assertEquals(1, store.drafts.value.size)
        store.updateDraftText("wa:mumma", "Reaching in 10 mins")
        assertEquals("Reaching in 10 mins", store.getDraft("wa:mumma")?.draftReply)

        store.removeDraft("wa:mumma", "Sent")
        assertNull(store.getDraft("wa:mumma"))
        assertEquals(0, store.drafts.value.size)

        store.addVip("Mumma")
        store.addVip("Boss")
        store.setVipTimeout(60)

        val reloaded = NotificationInboxStore(backend)
        assertEquals(listOf("Mumma", "Boss"), reloaded.vipConfig.value.contacts)
        assertEquals(60, reloaded.vipConfig.value.timeoutMinutes)
        assertNotNull(reloaded.summaryJson())
    }
}
