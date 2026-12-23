package com.jarvis.core.storage

import com.jarvis.core.agent.ContactNameMatcher
import com.jarvis.core.agent.DialectNormalizer
import com.jarvis.core.agent.MiniJson
import com.jarvis.core.audio.VoiceprintMath
import com.jarvis.core.audio.VoiceprintStore

data class BackupRestoreResult(
    val ok: Boolean,
    val message: String
)

/**
 * Pure-Kotlin offline backup/restore serializer for user setup:
 * - Voiceprint vector + sampleCount + modelName + threshold + lock enabled flag
 * - Learned dialect aliases
 * - Learned WhatsApp contact name aliases
 *
 * Uses Android's SAF file picker (`ACTION_CREATE_DOCUMENT` / `ACTION_OPEN_DOCUMENT`)
 * so ZERO storage or network permissions are required.
 */
object SetupBackupManager {
    const val BACKUP_VERSION = 1

    fun exportJson(
        voiceprintStore: VoiceprintStore?,
        dialectNormalizer: DialectNormalizer,
        contactAliases: ContactNameMatcher.ContactAliasResolver
    ): String {
        val sb = StringBuilder()
        sb.append("{\n")
        sb.append("  \"version\": $BACKUP_VERSION,\n")

        // Dialect aliases
        sb.append("  \"dialect_aliases\": ")
        sb.append(MiniJson.stringify(dialectNormalizer.listAliases()))
        sb.append(",\n")

        // Contact aliases
        sb.append("  \"contact_aliases\": ")
        sb.append(MiniJson.stringify(contactAliases.listAll()))
        sb.append(",\n")

        // Voiceprint
        val vp = voiceprintStore?.load()
        val emb = vp?.embedding
        if (vp != null && emb != null && vp.isEnrolled) {
            sb.append("  \"voiceprint\": {\n")
            sb.append("    \"embedding\": \"${VoiceprintMath.serializeEmbedding(emb)}\",\n")
            sb.append("    \"sample_count\": ${vp.sampleCount},\n")
            sb.append("    \"model_name\": ${MiniJson.stringify(mapOf("v" to vp.modelName)).removePrefix("{\"v\":").removeSuffix("}")},\n")
            sb.append("    \"enabled\": ${vp.enabled},\n")
            sb.append("    \"threshold\": ${vp.threshold}\n")
            sb.append("  }\n")
        } else {
            sb.append("  \"voiceprint\": null\n")
        }
        sb.append("}")
        return sb.toString()
    }

    fun importJson(
        rawJson: String,
        voiceprintStore: VoiceprintStore?,
        dialectNormalizer: DialectNormalizer,
        contactAliases: ContactNameMatcher.ContactAliasResolver
    ): BackupRestoreResult {
        val obj = MiniJson.parseObject(rawJson)
            ?: return BackupRestoreResult(false, "Invalid backup JSON file.")

        var dialectCount = 0
        var contactCount = 0
        var vpRestored = false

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

        val vpPart = if (vpRestored) "voiceprint ✓" else "no voiceprint"
        return BackupRestoreResult(
            true,
            "Restored $dialectCount dialect alias(es), $contactCount contact alias(es), $vpPart."
        )
    }
}
