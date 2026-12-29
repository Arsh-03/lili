package com.jarvis.core

import com.jarvis.core.agent.AliasKeyValueBackend
import com.jarvis.core.notifications.InboxDraft
import com.jarvis.core.notifications.NotificationInboxStore
import com.jarvis.core.notifications.VipConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
            canDirectReply = true,
            suggestions = listOf("On my way!", "Reaching in 10 mins")
        )
        store.upsertDraft(d)
        assertEquals(1, store.drafts.value.size)
        store.updateDraftText("wa:mumma", "Reaching in 10 mins")
        assertEquals("Reaching in 10 mins", store.getDraft("wa:mumma")?.draftReply)

        val aiUpdated = store.updateDraftWithAi("wa:mumma", "Heading home now, see you soon!")
        assertNotNull(aiUpdated)
        assertEquals("Gemma 4 E2B", aiUpdated?.draftSource)
        assertEquals("Heading home now, see you soon!", aiUpdated?.suggestions?.first())

        store.removeDraft("wa:mumma", "Sent")
        assertNull(store.getDraft("wa:mumma"))
        assertEquals(0, store.drafts.value.size)

        store.addVip("Mumma")
        store.addVip("Boss")
        store.setVipTimeout(120)
        store.toggleVipAutoReply("Mumma")
        store.setInstantAutoReply(true)
        store.setTimeoutAutoSend(true)
        store.setAutoReplyMessage("In a class, calling back soon!")

        val reloaded = NotificationInboxStore(backend)
        assertEquals(listOf("Mumma", "Boss"), reloaded.vipConfig.value.contacts)
        assertEquals(120, reloaded.vipConfig.value.timeoutMinutes)
        assertTrue(reloaded.vipConfig.value.isAutoReplyVip("mumma"))
        assertFalse(reloaded.vipConfig.value.isAutoReplyVip("Boss"))
        assertTrue(reloaded.vipConfig.value.instantAutoReply)
        assertTrue(reloaded.vipConfig.value.timeoutAutoSend)
        assertEquals("In a class, calling back soon!", reloaded.vipConfig.value.autoReplyMessage)
        assertTrue(VipConfig.ALLOWED_TIMEOUTS.contains(120))
        assertNotNull(reloaded.summaryJson())

        // Removing a VIP also clears its auto-reply flag.
        reloaded.removeVip("Mumma")
        assertFalse(reloaded.vipConfig.value.isAutoReplyVip("Mumma"))
    }

    @Test
    fun retainsUpToTwentyFiveConcurrentDrafts() {
        val store = NotificationInboxStore()
        for (i in 1..28) {
            store.upsertDraft(
                InboxDraft(
                    id = "wa:chat_$i",
                    packageName = "com.whatsapp",
                    appLabel = "WhatsApp",
                    sender = "User $i",
                    groupName = "",
                    incomingText = "Ping $i",
                    draftReply = "Reply $i",
                    timestampMs = i.toLong(),
                    isVip = false,
                    canDirectReply = true
                )
            )
        }
        assertEquals(NotificationInboxStore.MAX_DRAFTS, store.drafts.value.size)
        assertEquals("wa:chat_28", store.drafts.value.first().id)
        assertNull(store.getDraft("wa:chat_1"))
    }
}
