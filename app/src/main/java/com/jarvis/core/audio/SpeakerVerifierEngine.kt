package com.jarvis.core.audio

import android.content.res.AssetManager
import com.jarvis.core.storage.ModelPaths
import java.io.File
import java.util.Locale

enum class SpeakerLabel {
    OWNER,
    OTHER,
    UNENROLLED
}

data class SpeakerVerifyResult(
    val allowed: Boolean,
    val score: Double?,
    val status: String,
    val label: SpeakerLabel = SpeakerLabel.UNENROLLED
)

/**
 * Offline speaker verification ("only my voice executes commands") backed by sherpa-onnx v2.0.4
 * `SpeakerEmbeddingExtractor`.
 *
 * Verified against sherpa-onnx-2.0.4.aar bytecode:
 * - `SpeakerEmbeddingExtractorConfig(String model, int numThreads, boolean debug, String provider)`
 *   (`model` is a Kotlin `val` with NO setter — must use the 4-arg constructor.)
 * - `SpeakerEmbeddingExtractor(AssetManager?, SpeakerEmbeddingExtractorConfig)`
 * - `createStream()` -> `OnlineStream`
 * - `stream.acceptWaveform(float[], int)` / `stream.inputFinished()` / `stream.release()`
 * - `extractor.isReady(stream)` / `extractor.compute(stream)` -> `float[]` / `extractor.release()`
 */
class SpeakerVerifierEngine(
    private val speakerDir: File,
    private val store: VoiceprintStore,
    private val sampleRate: Int = VadChunker.SAMPLE_RATE_HZ
) {
    private val lock = Any()
    private var extractorInstance: Any? = null
    private var loadedModelPath: String = ""
    private var initFailedForPath: String = ""

    private val enrollmentSamples = mutableListOf<FloatArray>()

    @Volatile
    var enrollRemaining: Int = 0
        private set

    @Volatile
    var lastError: String? = null
        private set

    @Volatile
    var lastStatus: String = "IDLE"
        private set

    @Volatile
    var lastScore: Double? = null
        private set

    fun activeModelFile(): File? = ModelPaths.resolveSpeakerModelFile(speakerDir)

    fun activeModelName(): String = activeModelFile()?.name ?: "none"

    fun isModelPresent(): Boolean = activeModelFile() != null

    fun stored(): StoredVoiceprint = store.load()

    fun isLockActive(): Boolean {
        val current = store.load()
        return current.enabled && current.isEnrolled
    }

    fun startEnrollment(sampleCount: Int = ENROLL_SAMPLE_COUNT): Boolean {
        synchronized(lock) {
            if (!isModelPresent()) {
                lastError = "Import a speaker .onnx model first."
                lastStatus = "MODEL_MISSING"
                return false
            }
            if (!ensureLoadedLocked()) {
                lastStatus = "INIT_FAILED"
                return false
            }
            enrollmentSamples.clear()
            enrollRemaining = sampleCount.coerceIn(2, 5)
            lastError = null
            lastScore = null
            lastStatus = "ENROLLING (0/$sampleCount)"
            return true
        }
    }

    fun cancelEnrollment() {
        synchronized(lock) {
            enrollmentSamples.clear()
            enrollRemaining = 0
            lastStatus = if (isLockActive()) "LOCK_READY" else "IDLE"
        }
    }

    /**
     * Captures one spoken clip during enrollment. Returns true if the clip was consumed
     * by enrollment (so VoiceForegroundService skips command execution).
     */
    fun consumeEnrollmentClip(pcmSamples: ShortArray, clipSampleRate: Int = sampleRate): Boolean {
        synchronized(lock) {
            if (enrollRemaining <= 0) return false
            if (pcmSamples.size < MIN_SPEECH_SAMPLES) {
                lastStatus = "CLIP_TOO_SHORT (speak slightly longer)"
                return true
            }
            val emb = extractEmbeddingLocked(pcmSamples, clipSampleRate)
            if (emb == null) {
                lastStatus = "ENROLL_EXTRACT_FAILED"
                return true
            }
            enrollmentSamples.add(emb)
            enrollRemaining = (enrollRemaining - 1).coerceAtLeast(0)
            val total = enrollmentSamples.size + enrollRemaining
            if (enrollRemaining > 0) {
                lastStatus = "ENROLLING (${enrollmentSamples.size}/$total)"
                return true
            }

            val centroid = VoiceprintMath.averageEmbeddings(enrollmentSamples)
            enrollmentSamples.clear()
            if (centroid == null) {
                lastStatus = "ENROLL_FAILED"
                return true
            }
            val modelName = activeModelName()
            store.saveVoiceprint(centroid, total, modelName, autoEnable = true)
            lastError = null
            lastStatus = "ENROLLED ($total samples, lock ON)"
            return true
        }
    }

    /**
     * Verifies a spoken command chunk against the enrolled owner voiceprint.
     * Fails closed whenever Voice Lock is enabled so a third party cannot bypass security.
     */
    fun verify(pcmSamples: ShortArray, clipSampleRate: Int = sampleRate): SpeakerVerifyResult {
        val current = store.load()
        if (!current.enabled) {
            return SpeakerVerifyResult(allowed = true, score = null, status = "LOCK_OFF", label = SpeakerLabel.UNENROLLED)
        }
        if (!current.isEnrolled || current.embedding == null) {
            return SpeakerVerifyResult(allowed = false, score = null, status = "NOT_ENROLLED", label = SpeakerLabel.UNENROLLED)
        }
        return verifyAgainstEnrolled(current, pcmSamples, clipSampleRate)
    }

    /**
     * Classifies who spoke an ambient clip for Pocket / Lazy Mode commitment capture.
     * Never returns OWNER unless an enrolled voiceprint actually matches above threshold.
     */
    fun classifyLabel(pcmSamples: ShortArray, clipSampleRate: Int = sampleRate): SpeakerLabel {
        val current = store.load()
        if (!current.isEnrolled || current.embedding == null) return SpeakerLabel.UNENROLLED
        return verifyAgainstEnrolled(current, pcmSamples, clipSampleRate).label
    }

    private fun verifyAgainstEnrolled(
        current: StoredVoiceprint,
        pcmSamples: ShortArray,
        clipSampleRate: Int
    ): SpeakerVerifyResult {
        val enrolledEmb = current.embedding ?: return SpeakerVerifyResult(false, null, "NOT_ENROLLED", SpeakerLabel.UNENROLLED)
        synchronized(lock) {
            val activeName = activeModelName()
            if (activeName == "none") {
                lastStatus = "MODEL_MISSING"
                lastScore = null
                return SpeakerVerifyResult(false, null, "BLOCKED (speaker model missing)", SpeakerLabel.UNENROLLED)
            }
            if (current.modelName.isNotEmpty() && current.modelName != activeName) {
                lastStatus = "RE_ENROLL_REQUIRED"
                lastScore = null
                return SpeakerVerifyResult(false, null, "BLOCKED (model changed — re-enroll)", SpeakerLabel.UNENROLLED)
            }
            if (!ensureLoadedLocked()) {
                lastStatus = "INIT_FAILED"
                lastScore = null
                return SpeakerVerifyResult(false, null, "BLOCKED (speaker init failed)", SpeakerLabel.UNENROLLED)
            }
            if (pcmSamples.size < MIN_SPEECH_SAMPLES) {
                lastStatus = "TOO_SHORT"
                lastScore = null
                return SpeakerVerifyResult(false, null, "BLOCKED (clip too short to verify)", SpeakerLabel.OTHER)
            }
            val emb = extractEmbeddingLocked(pcmSamples, clipSampleRate) ?: run {
                lastStatus = "EXTRACT_FAILED"
                lastScore = null
                return SpeakerVerifyResult(false, null, "BLOCKED (voice extract failed)", SpeakerLabel.UNENROLLED)
            }
            val score = VoiceprintMath.cosineSimilarity(emb, enrolledEmb)
            lastScore = score
            val scoreText = String.format(Locale.US, "%.2f", score)
            val threshText = String.format(Locale.US, "%.2f", current.threshold)
            return if (VoiceprintMath.isMatch(score, current.threshold)) {
                lastStatus = "MATCH ($scoreText)"
                SpeakerVerifyResult(true, score, "MATCH ($scoreText)", SpeakerLabel.OWNER)
            } else {
                lastStatus = "REJECTED ($scoreText < $threshText)"
                SpeakerVerifyResult(false, score, "REJECTED ($scoreText < $threshText)", SpeakerLabel.OTHER)
            }
        }
    }

    fun setLockEnabled(enabled: Boolean): StoredVoiceprint {
        val updated = store.setEnabled(enabled)
        lastStatus = if (updated.enabled) "LOCK_READY" else "LOCK_OFF"
        return updated
    }

    fun setThreshold(threshold: Double): StoredVoiceprint = store.setThreshold(threshold)

    fun clearVoiceprint(): StoredVoiceprint {
        synchronized(lock) {
            enrollmentSamples.clear()
            enrollRemaining = 0
            lastScore = null
            lastStatus = "CLEARED"
            return store.clear()
        }
    }

    fun onModelImported() {
        synchronized(lock) {
            initFailedForPath = ""
            lastError = null
            releaseLocked()
        }
    }

    fun release() {
        synchronized(lock) {
            releaseLocked()
        }
    }

    private fun ensureLoadedLocked(): Boolean {
        val modelFile = activeModelFile() ?: run {
            if (extractorInstance != null) releaseLocked()
            return false
        }
        val path = modelFile.absolutePath
        if (extractorInstance != null && loadedModelPath == path) return true
        if (initFailedForPath == path) return false
        if (!isSherpaSpeakerPresent()) {
            lastError = "sherpa-onnx SpeakerEmbeddingExtractor class missing"
            initFailedForPath = path
            return false
        }

        return try {
            releaseLocked()
            val cfgCls = Class.forName("com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig")
            val cfgCtor = cfgCls.getConstructor(
                String::class.java,
                Int::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
                String::class.java
            )
            val cfg = cfgCtor.newInstance(path, 2, false, "cpu")
            val extCls = Class.forName("com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor")
            val extCtor = extCls.getConstructor(AssetManager::class.java, cfgCls)
            extractorInstance = extCtor.newInstance(null, cfg)
            loadedModelPath = path
            initFailedForPath = ""
            lastError = null
            true
        } catch (t: Throwable) {
            lastError = t.cause?.message ?: t.message ?: t.javaClass.simpleName
            initFailedForPath = path
            extractorInstance = null
            false
        }
    }

    private fun extractEmbeddingLocked(pcmSamples: ShortArray, clipSampleRate: Int): FloatArray? {
        val extractor = extractorInstance ?: return null
        var stream: Any? = null
        return try {
            val floats = FloatArray(pcmSamples.size) { i ->
                pcmSamples[i].toFloat() * INV_32768
            }
            stream = extractor.javaClass.getMethod("createStream").invoke(extractor) ?: return null
            val accept = stream.javaClass.getMethod(
                "acceptWaveform",
                FloatArray::class.java,
                Int::class.javaPrimitiveType
            )
            accept.invoke(stream, floats, clipSampleRate)
            stream.javaClass.getMethod("inputFinished").invoke(stream)

            val isReady = extractor.javaClass
                .getMethod("isReady", stream.javaClass)
                .invoke(extractor, stream) as? Boolean ?: false
            if (!isReady) {
                lastError = "Speaker stream not ready (audio too short)."
                return null
            }
            val emb = extractor.javaClass
                .getMethod("compute", stream.javaClass)
                .invoke(extractor, stream) as? FloatArray
            if (emb == null || emb.isEmpty()) {
                lastError = "Empty speaker embedding."
                return null
            }
            lastError = null
            emb
        } catch (t: Throwable) {
            lastError = t.cause?.message ?: t.message ?: t.javaClass.simpleName
            null
        } finally {
            try {
                stream?.javaClass?.getMethod("release")?.invoke(stream)
            } catch (_: Throwable) {
                // Safe stream cleanup.
            }
        }
    }

    private fun releaseLocked() {
        try {
            extractorInstance?.javaClass?.getMethod("release")?.invoke(extractorInstance)
        } catch (_: Throwable) {
            // Safe cleanup.
        } finally {
            extractorInstance = null
            loadedModelPath = ""
        }
    }

    private fun isSherpaSpeakerPresent(): Boolean = try {
        Class.forName("com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor")
        true
    } catch (_: ClassNotFoundException) {
        false
    }

    companion object {
        const val ENROLL_SAMPLE_COUNT = 3
        const val MIN_SPEECH_SAMPLES = 4_800 // 0.3s at 16 kHz
        private const val INV_32768 = 1.0f / 32768.0f
    }
}
