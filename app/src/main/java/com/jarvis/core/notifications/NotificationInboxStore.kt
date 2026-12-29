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
    val canDirectReply: Boolean,
    val suggestions: List<String> = emptyList(),
    val draftSource: String = "Offline Smart"
)

data class VipConfig(
    val contacts: List<String> = emptyList(),
    val timeoutMinutes: Int = DEFAULT_TIMEOUT_MINUTES,
    val autoReplyContacts: Set<String> = emptySet(),
    val instantAutoReply: Boolean = false,
    val timeoutAutoSend: Boolean = false,
    val autoReplyMessage: String = DEFAULT_AUTO_REPLY_MESSAGE
) {
    fun isAutoReplyVip(name: String): Boolean {
        val target = name.trim()
        if (target.isEmpty()) return false
        return autoReplyContacts.any { it.equals(target, ignoreCase = true) }
    }

    companion object {
        const val DEFAULT_TIMEOUT_MINUTES = 30
        const val DEFAULT_AUTO_REPLY_MESSAGE =
            "Hey, I'm away from my phone right now — I'll reply as soon as I'm free!"
        val ALLOWED_TIMEOUTS = listOf(15, 30, 60, 120)
    }
}

/**
 * Pure-Kotlin state store for pending quick-reply drafts and persistent VIP reminder / auto-reply config.
 * Drafts live in memory (zero notification content persisted to disk unless user saves a note);
 * only VIP contact names, auto-reply flags, trigger message, and timeout persist via encrypted [AliasKeyValueBackend].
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

    fun updateDraftWithAi(id: String, aiReply: String): InboxDraft? {
        val cleaned = aiReply.trim()
        if (cleaned.isEmpty()) return null
        synchronized(lock) {
            val existing = draftsMap[id] ?: return null
            val merged = (listOf(cleaned) + existing.suggestions)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinctBy { it.lowercase() }
                .take(3)
            val updated = existing.copy(
                draftReply = cleaned,
                suggestions = merged,
                draftSource = "Gemma 4 E2B"
            )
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
        val next = current.copy(
            contacts = current.contacts.filterNot { it.equals(name, ignoreCase = true) },
            autoReplyContacts = current.autoReplyContacts.filterNot { it.equals(name, ignoreCase = true) }.toSet()
        )
        saveVipConfig(next)
        return next
    }

    fun toggleVipAutoReply(name: String): VipConfig {
        val cleaned = name.trim()
        if (cleaned.isEmpty()) return _vipConfig.value
        val current = _vipConfig.value
        val exists = current.autoReplyContacts.any { it.equals(cleaned, ignoreCase = true) }
        val nextSet = if (exists) {
            current.autoReplyContacts.filterNot { it.equals(cleaned, ignoreCase = true) }.toSet()
        } else {
            current.autoReplyContacts + cleaned
        }
        val next = current.copy(autoReplyContacts = nextSet)
        saveVipConfig(next)
        return next
    }

    fun setInstantAutoReply(enabled: Boolean): VipConfig {
        val next = _vipConfig.value.copy(instantAutoReply = enabled)
        saveVipConfig(next)
        return next
    }

    fun setTimeoutAutoSend(enabled: Boolean): VipConfig {
        val next = _vipConfig.value.copy(timeoutAutoSend = enabled)
        saveVipConfig(next)
        return next
    }

    fun setAutoReplyMessage(message: String): VipConfig {
        val cleaned = message.trim().take(240).ifEmpty { VipConfig.DEFAULT_AUTO_REPLY_MESSAGE }
        val next = _vipConfig.value.copy(autoReplyMessage = cleaned)
        saveVipConfig(next)
        return next
    }

    fun setVipTimeout(minutes: Int): VipConfig {
        val clamped = minutes.coerceIn(5, 180)
        val next = _vipConfig.value.copy(timeoutMinutes = clamped)
        saveVipConfig(next)
        return next
    }

    fun replaceVipConfig(
        contacts: List<String>,
        timeoutMinutes: Int,
        autoReplyContacts: Collection<String> = emptyList(),
        instantAutoReply: Boolean = false,
        timeoutAutoSend: Boolean = false,
        autoReplyMessage: String = VipConfig.DEFAULT_AUTO_REPLY_MESSAGE
    ): VipConfig {
        val cleaned = contacts.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }.take(30)
        val allowedLower = cleaned.map { it.lowercase() }.toSet()
        val cleanedAuto = autoReplyContacts
            .map { it.trim() }
            .filter { it.isNotEmpty() && it.lowercase() in allowedLower }
            .distinctBy { it.lowercase() }
            .toSet()
        val next = VipConfig(
            contacts = cleaned,
            timeoutMinutes = timeoutMinutes.coerceIn(5, 180),
            autoReplyContacts = cleanedAuto,
            instantAutoReply = instantAutoReply,
            timeoutAutoSend = timeoutAutoSend,
            autoReplyMessage = autoReplyMessage.trim().take(240).ifEmpty { VipConfig.DEFAULT_AUTO_REPLY_MESSAGE }
        )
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
        val rawAutoList = entries[KEY_VIP_AUTO_CONTACTS].orEmpty()
        val autoContacts = if (rawAutoList.isBlank()) {
            emptySet()
        } else {
            rawAutoList.split('\n').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        }
        val instant = entries[KEY_VIP_INSTANT_AUTO] == "true"
        val timeoutSend = entries[KEY_VIP_TIMEOUT_AUTO] == "true"
        val msg = entries[KEY_VIP_AUTO_MESSAGE]?.trim()?.takeIf { it.isNotEmpty() }
            ?: VipConfig.DEFAULT_AUTO_REPLY_MESSAGE
        return VipConfig(
            contacts = contacts,
            timeoutMinutes = timeout,
            autoReplyContacts = autoContacts,
            instantAutoReply = instant,
            timeoutAutoSend = timeoutSend,
            autoReplyMessage = msg
        )
    }

    private fun saveVipConfig(config: VipConfig) {
        _vipConfig.value = config
        backend?.putString(KEY_VIP_LIST, config.contacts.joinToString("\n"))
        backend?.putString(KEY_VIP_TIMEOUT, config.timeoutMinutes.toString())
        backend?.putString(KEY_VIP_AUTO_CONTACTS, config.autoReplyContacts.joinToString("\n"))
        backend?.putString(KEY_VIP_INSTANT_AUTO, if (config.instantAutoReply) "true" else "false")
        backend?.putString(KEY_VIP_TIMEOUT_AUTO, if (config.timeoutAutoSend) "true" else "false")
        backend?.putString(KEY_VIP_AUTO_MESSAGE, config.autoReplyMessage)
    }

    fun toBackupMap(): Map<String, Any> = mapOf(
        "contacts" to _vipConfig.value.contacts,
        "timeout_minutes" to _vipConfig.value.timeoutMinutes,
        "auto_reply_contacts" to _vipConfig.value.autoReplyContacts.toList(),
        "instant_auto_reply" to _vipConfig.value.instantAutoReply,
        "timeout_auto_send" to _vipConfig.value.timeoutAutoSend,
        "auto_reply_message" to _vipConfig.value.autoReplyMessage
    )

    fun summaryJson(): String = MiniJson.stringify(
        mapOf(
            "pending_count" to _drafts.value.size,
            "vip_contacts" to _vipConfig.value.contacts,
            "vip_timeout_minutes" to _vipConfig.value.timeoutMinutes,
            "auto_reply_count" to _vipConfig.value.autoReplyContacts.size,
            "instant_auto_reply" to _vipConfig.value.instantAutoReply,
            "timeout_auto_send" to _vipConfig.value.timeoutAutoSend
        )
    )

    companion object {
        const val MAX_DRAFTS = 25
        private const val KEY_VIP_LIST = "vip::contacts"
        private const val KEY_VIP_TIMEOUT = "vip::timeout_minutes"
        private const val KEY_VIP_AUTO_CONTACTS = "vip::auto_reply_contacts"
        private const val KEY_VIP_INSTANT_AUTO = "vip::instant_auto_reply"
        private const val KEY_VIP_TIMEOUT_AUTO = "vip::timeout_auto_send"
        private const val KEY_VIP_AUTO_MESSAGE = "vip::auto_reply_message"
    }
}
