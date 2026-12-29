package com.jarvis.core.storage

import com.jarvis.core.agent.ContactNameMatcher
import com.jarvis.core.agent.DialectNormalizer
import com.jarvis.core.agent.MiniJson
import com.jarvis.core.audio.VoiceprintMath
import com.jarvis.core.audio.VoiceprintStore
import com.jarvis.core.notifications.NotificationInboxStore
import com.jarvis.core.vault.CommitmentStore
import com.jarvis.core.vault.MemoryStore
import com.jarvis.core.vault.NotesStore

data class BackupRestoreResult(
    val ok: Boolean,
    val message: String
)

/**
 * Pure-Kotlin offline backup/restore serializer (v2, backwards-compatible with v1):
 * - Voiceprint vector + sampleCount + modelName + threshold + lock enabled flag
 * - Learned dialect aliases & WhatsApp contact name aliases
 * - VIP reminder list + timeout
 * - Encrypted Vault: notes, memory, commitments
 * - Assistant Persona (preset + custom override) & Kokoro voice/speed
 *
 * Uses Android's SAF file picker (`ACTION_CREATE_DOCUMENT` / `ACTION_OPEN_DOCUMENT`)
 * so ZERO storage or network permissions are required.
 */
object SetupBackupManager {
    const val BACKUP_VERSION = 2

    fun exportJson(
        voiceprintStore: VoiceprintStore?,
        dialectNormalizer: DialectNormalizer,
        contactAliases: ContactNameMatcher.ContactAliasResolver,
        inboxStore: NotificationInboxStore? = null,
        notesStore: NotesStore? = null,
        memoryStore: MemoryStore? = null,
        commitmentStore: CommitmentStore? = null,
        assistantSettings: AssistantSettingsStore? = null
    ): String {
        val root = LinkedHashMap<String, Any?>()
        root["version"] = BACKUP_VERSION
        root["dialect_aliases"] = dialectNormalizer.listAliases()
        root["contact_aliases"] = contactAliases.listAll()

        val vp = voiceprintStore?.load()
        val emb = vp?.embedding
        root["voiceprint"] = if (vp != null && emb != null && vp.isEnrolled) {
            mapOf(
                "embedding" to VoiceprintMath.serializeEmbedding(emb),
                "sample_count" to vp.sampleCount,
                "model_name" to vp.modelName,
                "enabled" to vp.enabled,
                "threshold" to vp.threshold
            )
        } else {
            null
        }

        if (inboxStore != null) {
            root["vip_config"] = inboxStore.toBackupMap()
        }
        if (notesStore != null) {
            root["notes"] = notesStore.toBackupList()
        }
        if (memoryStore != null) {
            root["memory"] = memoryStore.toBackupList()
        }
        if (commitmentStore != null) {
            root["commitments"] = commitmentStore.toBackupList()
        }
        if (assistantSettings != null) {
            val s = assistantSettings.current()
            root["persona"] = mapOf(
                "preset" to s.personaPreset.name,
                "custom_prompt" to s.customPersonaPrompt
            )
            root["kokoro"] = mapOf(
                "speaker_id" to s.kokoroSpeakerId,
                "speed" to s.kokoroSpeed
            )
        }

        return MiniJson.stringify(root)
    }

    fun importJson(
        rawJson: String,
        voiceprintStore: VoiceprintStore?,
        dialectNormalizer: DialectNormalizer,
        contactAliases: ContactNameMatcher.ContactAliasResolver,
        inboxStore: NotificationInboxStore? = null,
        notesStore: NotesStore? = null,
        memoryStore: MemoryStore? = null,
        commitmentStore: CommitmentStore? = null,
        assistantSettings: AssistantSettingsStore? = null
    ): BackupRestoreResult {
        val obj = MiniJson.parseObject(rawJson)
            ?: return BackupRestoreResult(false, "Invalid backup JSON file.")

        var dialectCount = 0
        var contactCount = 0
        var vpRestored = false
        var notesCount = 0
        var memCount = 0
        var commitCount = 0
        var vipRestored = false
        var prefsRestored = false

        val dialectMap = obj["dialect_aliases"] as? Map<*, *>
        dialectMap?.forEach { (k, v) ->
            val key = (k as? String)?.trim().orEmpty()
            val value = (v as? String)?.trim().orEmpty()
            if (key.isNotEmpty() && value.isNotEmpty()) {
                dialectNormalizer.learnAlias(key, value)
                dialectCount++
            }
        }

        val contactMap = obj["contact_aliases"] as? Map<*, *>
        contactMap?.forEach { (k, v) ->
            val key = (k as? String)?.trim().orEmpty()
            val value = (v as? String)?.trim().orEmpty()
            if (key.isNotEmpty() && value.isNotEmpty()) {
                contactAliases.learn(key, value)
                contactCount++
            }
        }

        val vpObj = obj["voiceprint"] as? Map<*, *>
        if (vpObj != null && voiceprintStore != null) {
            val embStr = vpObj["embedding"] as? String
            val emb = VoiceprintMath.deserializeEmbedding(embStr)
            if (emb != null && emb.isNotEmpty()) {
                val sampleCount = (vpObj["sample_count"] as? Number)?.toInt() ?: 3
                val modelName = (vpObj["model_name"] as? String).orEmpty()
                val enabled = (vpObj["enabled"] as? Boolean) ?: true
                val threshold = (vpObj["threshold"] as? Number)?.toDouble() ?: 0.60
                voiceprintStore.saveVoiceprint(emb, sampleCount, modelName, autoEnable = enabled)
                voiceprintStore.setThreshold(threshold)
                if (!enabled) voiceprintStore.setEnabled(false)
                vpRestored = true
            }
        }

        val vipObj = obj["vip_config"] as? Map<*, *>
        if (vipObj != null && inboxStore != null) {
            val list = (vipObj["contacts"] as? List<*>)?.mapNotNull { it as? String }.orEmpty()
            val timeout = (vipObj["timeout_minutes"] as? Number)?.toInt() ?: 30
            val autoList = (vipObj["auto_reply_contacts"] as? List<*>)?.mapNotNull { it as? String }.orEmpty()
            val instantAuto = (vipObj["instant_auto_reply"] as? Boolean) ?: false
            val timeoutAuto = (vipObj["timeout_auto_send"] as? Boolean) ?: false
            val autoMsg = (vipObj["auto_reply_message"] as? String)
                ?: com.jarvis.core.notifications.VipConfig.DEFAULT_AUTO_REPLY_MESSAGE
            inboxStore.replaceVipConfig(
                contacts = list,
                timeoutMinutes = timeout,
                autoReplyContacts = autoList,
                instantAutoReply = instantAuto,
                timeoutAutoSend = timeoutAuto,
                autoReplyMessage = autoMsg
            )
            vipRestored = true
        }

        val notesList = obj["notes"] as? List<*>
        if (notesList != null && notesStore != null) {
            notesCount = notesStore.restoreFromList(notesList)
        }

        val memList = obj["memory"] as? List<*>
        if (memList != null && memoryStore != null) {
            memCount = memoryStore.restoreFromList(memList)
        }

        val commitList = obj["commitments"] as? List<*>
        if (commitList != null && commitmentStore != null) {
            commitCount = commitmentStore.restoreFromList(commitList)
        }

        if (assistantSettings != null) {
            val personaObj = obj["persona"] as? Map<*, *>
            if (personaObj != null) {
                assistantSettings.setPersonaPreset(PersonaPreset.fromName(personaObj["preset"] as? String))
                assistantSettings.setCustomPersonaPrompt((personaObj["custom_prompt"] as? String).orEmpty())
                prefsRestored = true
            }
            val kokoroObj = obj["kokoro"] as? Map<*, *>
            if (kokoroObj != null) {
                val sid = (kokoroObj["speaker_id"] as? Number)?.toInt()
                val spd = (kokoroObj["speed"] as? Number)?.toFloat()
                if (sid != null) assistantSettings.setKokoroSpeakerId(sid)
                if (spd != null) assistantSettings.setKokoroSpeed(spd)
                prefsRestored = true
            }
        }

        val parts = mutableListOf<String>()
        parts.add("$dialectCount alias(es)")
        parts.add("$contactCount contact(s)")
        parts.add(if (vpRestored) "voiceprint ✓" else "no voiceprint")
        if (vipRestored) parts.add("VIP ✓")
        if (notesCount > 0) parts.add("$notesCount note(s)")
        if (memCount > 0) parts.add("$memCount memory")
        if (commitCount > 0) parts.add("$commitCount commitment(s)")
        if (prefsRestored) parts.add("persona/voice ✓")

        return BackupRestoreResult(true, "Restored: ${parts.joinToString(", ")}.")
    }
}
