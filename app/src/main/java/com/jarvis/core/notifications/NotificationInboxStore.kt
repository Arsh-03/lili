package com.jarvis.core.notifications

import com.jarvis.core.agent.AliasKeyValueBackend
import com.jarvis.core.agent.MiniJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class InboxDraft(
    val id: String,
    val packageName: String,
    val appLabel: String,
    val sender: String,
    val groupName: String,
    val incomingText: String,
    val draftReply: String,
    val timestampMs: Long,
    val isVip: Boolean,
    val canDirectReply: Boolean
)

data class VipConfig(
    val contacts: List<String> = emptyList(),
    val timeoutMinutes: Int = DEFAULT_TIMEOUT_MINUTES
) {
    companion object {
        const val DEFAULT_TIMEOUT_MINUTES = 30
        val ALLOWED_TIMEOUTS = listOf(15, 30, 60)
    }
}

/**
 * Pure-Kotlin state store for pending quick-reply drafts and persistent VIP reminder config.
 * Drafts live in memory (zero notification content persisted to disk unless user saves a note);
 * only VIP contact names + timeout persist via encrypted [AliasKeyValueBackend].
 */
class NotificationInboxStore(
    private val backend: AliasKeyValueBackend? = null
) {
    private val lock = Any()
    private val draftsMap = LinkedHashMap<String, InboxDraft>()

    private val _drafts = MutableStateFlow<List<InboxDraft>>(emptyList())
    val drafts: StateFlow<List<InboxDraft>> = _drafts.asStateFlow()

    private val _vipConfig = MutableStateFlow(loadVipConfig())
    val vipConfig: StateFlow<VipConfig> = _vipConfig.asStateFlow()

    private val _lastEventNote = MutableStateFlow("")
    val lastEventNote: StateFlow<String> = _lastEventNote.asStateFlow()

    fun upsertDraft(draft: InboxDraft) {
        synchronized(lock) {
            draftsMap.remove(draft.id)
            draftsMap[draft.id] = draft
            while (draftsMap.size > MAX_DRAFTS) {
                val oldestKey = draftsMap.keys.first()
                draftsMap.remove(oldestKey)
            }
            publishDraftsLocked()
        }
    }

    fun updateDraftText(id: String, newReply: String): InboxDraft? {
        synchronized(lock) {
            val existing = draftsMap[id] ?: return null
            val updated = existing.copy(draftReply = newReply)
            draftsMap[id] = updated
            publishDraftsLocked()
            return updated
        }
    }

    fun getDraft(id: String): InboxDraft? = synchronized(lock) { draftsMap[id] }

    fun removeDraft(id: String, note: String = ""): InboxDraft? {
        synchronized(lock) {
            val removed = draftsMap.remove(id)
            publishDraftsLocked()
            if (note.isNotEmpty()) _lastEventNote.value = note
            return removed
        }
    }

    fun clearAllDrafts() {
        synchronized(lock) {
            draftsMap.clear()
            publishDraftsLocked()
        }
    }

    fun setNote(note: String) {
        _lastEventNote.value = note
    }

    fun latestDraft(): InboxDraft? = synchronized(lock) {
        draftsMap.values.lastOrNull()
    }

    fun addVip(name: String): VipConfig {
        val cleaned = name.trim()
        if (cleaned.isEmpty()) return _vipConfig.value
        val current = _vipConfig.value
        if (current.contacts.any { it.equals(cleaned, ignoreCase = true) }) return current
        val next = current.copy(contacts = (current.contacts + cleaned).take(30))
        saveVipConfig(next)
        return next
    }

    fun removeVip(name: String): VipConfig {
        val current = _vipConfig.value
        val next = current.copy(contacts = current.contacts.filterNot { it.equals(name, ignoreCase = true) })
        saveVipConfig(next)
        return next
    }

    fun setVipTimeout(minutes: Int): VipConfig {
        val clamped = minutes.coerceIn(5, 180)
        val next = _vipConfig.value.copy(timeoutMinutes = clamped)
        saveVipConfig(next)
        return next
    }

    fun replaceVipConfig(contacts: List<String>, timeoutMinutes: Int): VipConfig {
        val cleaned = contacts.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }.take(30)
        val next = VipConfig(cleaned, timeoutMinutes.coerceIn(5, 180))
        saveVipConfig(next)
        return next
    }

    private fun publishDraftsLocked() {
        _drafts.value = draftsMap.values.toList().reversed()
    }

    private fun loadVipConfig(): VipConfig {
        val entries = backend?.getAllEntries().orEmpty()
        val rawList = entries[KEY_VIP_LIST].orEmpty()
        val contacts = if (rawList.isBlank()) {
            emptyList()
        } else {
            rawList.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        }
        val timeout = entries[KEY_VIP_TIMEOUT]?.toIntOrNull()?.coerceIn(5, 180)
            ?: VipConfig.DEFAULT_TIMEOUT_MINUTES
        return VipConfig(contacts, timeout)
    }

    private fun saveVipConfig(config: VipConfig) {
        _vipConfig.value = config
        backend?.putString(KEY_VIP_LIST, config.contacts.joinToString("\n"))
        backend?.putString(KEY_VIP_TIMEOUT, config.timeoutMinutes.toString())
    }

    fun toBackupMap(): Map<String, Any> = mapOf(
        "contacts" to _vipConfig.value.contacts,
        "timeout_minutes" to _vipConfig.value.timeoutMinutes
    )

    fun summaryJson(): String = MiniJson.stringify(
        mapOf(
            "pending_count" to _drafts.value.size,
            "vip_contacts" to _vipConfig.value.contacts,
            "vip_timeout_minutes" to _vipConfig.value.timeoutMinutes
        )
    )

    companion object {
        private const val MAX_DRAFTS = 20
        private const val KEY_VIP_LIST = "vip::contacts"
        private const val KEY_VIP_TIMEOUT = "vip::timeout_minutes"
    }
}
