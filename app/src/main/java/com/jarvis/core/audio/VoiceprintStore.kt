package com.jarvis.core.audio

import com.jarvis.core.agent.AliasKeyValueBackend
import java.util.Locale

data class StoredVoiceprint(
    val embedding: FloatArray? = null,
    val sampleCount: Int = 0,
    val modelName: String = "",
    val enabled: Boolean = false,
    val threshold: Double = DEFAULT_THRESHOLD
) {
    val isEnrolled: Boolean
        get() = embedding != null && embedding.isNotEmpty() && sampleCount > 0

    companion object {
        const val DEFAULT_THRESHOLD = 0.60
        const val MIN_THRESHOLD = 0.40
        const val MAX_THRESHOLD = 0.85
    }
}

/**
 * Persists the owner's encrypted voiceprint centroid and lock settings via [AliasKeyValueBackend]
 * (backed by `JarvisApp.localStore` on Android; pure-Kotlin fake in JVM tests).
 */
class VoiceprintStore(
    private val backend: AliasKeyValueBackend
) {
    fun load(): StoredVoiceprint {
        val map = backend.getAllEntries()
        val embedding = VoiceprintMath.deserializeEmbedding(map[KEY_EMBEDDING])
        val count = map[KEY_SAMPLE_COUNT]?.toIntOrNull() ?: 0
        val modelName = map[KEY_MODEL_NAME].orEmpty()
        val enabled = map[KEY_ENABLED] == "true"
        val threshold = (map[KEY_THRESHOLD]?.toDoubleOrNull() ?: StoredVoiceprint.DEFAULT_THRESHOLD)
            .coerceIn(StoredVoiceprint.MIN_THRESHOLD, StoredVoiceprint.MAX_THRESHOLD)
        return StoredVoiceprint(
            embedding = embedding,
            sampleCount = if (embedding != null) count.coerceAtLeast(1) else 0,
            modelName = modelName,
            enabled = enabled && embedding != null,
            threshold = threshold
        )
    }

    fun saveVoiceprint(
        embedding: FloatArray,
        sampleCount: Int,
        modelName: String,
        autoEnable: Boolean = true
    ): StoredVoiceprint {
        val normalized = VoiceprintMath.l2Normalize(embedding)
        backend.putString(KEY_EMBEDDING, VoiceprintMath.serializeEmbedding(normalized))
        backend.putString(KEY_SAMPLE_COUNT, sampleCount.coerceAtLeast(1).toString())
        backend.putString(KEY_MODEL_NAME, modelName)
        if (autoEnable) {
            backend.putString(KEY_ENABLED, "true")
        }
        return load()
    }

    fun setEnabled(enabled: Boolean): StoredVoiceprint {
        backend.putString(KEY_ENABLED, if (enabled) "true" else "false")
        return load()
    }

    fun setThreshold(threshold: Double): StoredVoiceprint {
        val clamped = threshold.coerceIn(StoredVoiceprint.MIN_THRESHOLD, StoredVoiceprint.MAX_THRESHOLD)
        backend.putString(KEY_THRESHOLD, String.format(Locale.US, "%.2f", clamped))
        return load()
    }

    fun clear(): StoredVoiceprint {
        backend.removeKey(KEY_EMBEDDING)
        backend.removeKey(KEY_SAMPLE_COUNT)
        backend.removeKey(KEY_MODEL_NAME)
        backend.putString(KEY_ENABLED, "false")
        return load()
    }

    companion object {
        private const val KEY_EMBEDDING = "voiceprint::embedding"
        private const val KEY_SAMPLE_COUNT = "voiceprint::sample_count"
        private const val KEY_MODEL_NAME = "voiceprint::model_name"
        private const val KEY_ENABLED = "voiceprint::enabled"
        private const val KEY_THRESHOLD = "voiceprint::threshold"
    }
}
