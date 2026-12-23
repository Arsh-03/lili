package com.jarvis.core.audio

import android.content.Context
import android.content.res.AssetManager
import com.jarvis.core.storage.ModelPaths
import com.jarvis.core.storage.WhisperResolvedFiles
import java.io.File

enum class SttAvailability {
    READY,
    MISSING_SHERPA_AAR,
    MISSING_WHISPER_MODEL_FILES,
    INIT_FAILED
}

enum class WhisperMode(val label: String, val language: String, val task: String) {
    ENGLISH("EN", "en", "transcribe"),
    AUTO_TRANSLATE("Auto→EN", "", "translate")
}

/**
 * Offline Whisper STT adapter backed by the already-bundled sherpa-onnx v2.0.4 AAR.
 * - Lazy-loads only when enabled and model files exist in app-private `files/models/whisper/`.
 * - Supports Indian English (`en` / `transcribe`) and multilingual Hindi/regional auto-translate (`translate`).
 * - Releases native recognizer cleanly on demand to reclaim RAM on 8 GB phones.
 */
class WhisperSttEngine(
    private val context: Context,
    private val modelDir: File = ModelPaths.whisperDir(context.filesDir),
    private val availableMemoryProvider: (() -> Pair<Long, Boolean>)? = null
) {
    private val lock = Any()

    @Volatile
    private var availability: SttAvailability = checkAvailability()

    @Volatile
    var lastError: String? = null
        private set

    @Volatile
    var mode: WhisperMode = WhisperMode.ENGLISH

    @Volatile
    var policy: WhisperTierPolicy = WhisperTierPolicy.AUTO

    @Volatile
    var activeTier: WhisperTier? = null
        private set

    @Volatile
    var lastSwitchReason: String = "idle"
        private set

    private var recognizerInstance: Any? = null
    private var loadedSignature: String = ""

    fun getAvailability(): SttAvailability = availability

    fun getModelDir(): File = modelDir

    fun activeModelLabel(): String {
        val tiers = ModelPaths.resolveAvailableWhisperTiers(modelDir)
        val tierKey = activeTier?.key
        val resolved = if (tierKey != null) tiers[tierKey] else null
        return (resolved ?: tiers["small"] ?: tiers["base"] ?: ModelPaths.resolveWhisperFiles(modelDir)).modelLabel
    }

    fun availableTierSummary(): String {
        val tiers = ModelPaths.resolveAvailableWhisperTiers(modelDir)
        val baseTag = if (tiers.containsKey("base")) "base ✓" else "base —"
        val smallTag = if (tiers.containsKey("small")) "small ✓" else "small —"
        return "$baseTag | $smallTag"
    }

    fun isLoaded(): Boolean = synchronized(lock) { recognizerInstance != null }

    fun missingItems(): List<String> = ModelPaths.resolveWhisperFiles(modelDir).missingItems()

    fun checkAvailability(): SttAvailability {
        val sherpaPresent = try {
            Class.forName("com.k2fsa.sherpa.onnx.OfflineRecognizer")
            true
        } catch (_: ClassNotFoundException) {
            false
        }
        if (!sherpaPresent) return SttAvailability.MISSING_SHERPA_AAR

        val tiers = ModelPaths.resolveAvailableWhisperTiers(modelDir)
        return if (tiers.isNotEmpty()) {
            SttAvailability.READY
        } else {
            SttAvailability.MISSING_WHISPER_MODEL_FILES
        }
    }

    /**
     * Transcribes 16 kHz mono PCM-16 audio locally using sherpa-onnx Whisper.
     * Automatically selects `small` vs `base` based on live RAM headroom (keeping only one
     * model loaded at a time) and returns null to fall back cleanly to Whistle under critical RAM.
     */
    fun transcribe(pcmSamples: ShortArray, sampleRate: Int): String? {
        if (pcmSamples.isEmpty() || sampleRate != 16_000) return null
        synchronized(lock) {
            availability = checkAvailability()
            if (availability != SttAvailability.READY) {
                lastError = if (availability == SttAvailability.MISSING_WHISPER_MODEL_FILES) {
                    "Missing: ${missingItems().joinToString(", ")}"
                } else {
                    "sherpa-onnx AAR missing"
                }
                return null
            }

            return try {
                val tiers = ModelPaths.resolveAvailableWhisperTiers(modelDir)
                val (availMb, lowMem) = availableMemoryProvider?.invoke()
                    ?: (WhisperTierSelector.PROMOTE_SMALL_MIN_MB to false)
                val selection = WhisperTierSelector.select(
                    policy = policy,
                    currentTier = activeTier,
                    hasBase = tiers.containsKey("base"),
                    hasSmall = tiers.containsKey("small"),
                    availableSystemMb = availMb,
                    isLowMemory = lowMem
                )
                lastSwitchReason = selection.reason
                val chosenTier = selection.tier ?: run {
                    // Critical RAM pressure: release Whisper and let VoiceForegroundService use Whistle.
                    releaseLocked()
                    return null
                }
                val resolved = tiers[chosenTier.key] ?: return null
                val targetMode = mode
                val signature = "${resolved.encoderFile!!.absolutePath}|${targetMode.name}"

                // Recreate recognizer only if selected tier/model files or EN/Auto→EN mode changed.
                if (recognizerInstance != null && loadedSignature != signature) {
                    releaseLocked()
                }
                val recognizer = recognizerInstance ?: initializeViaReflection(resolved, targetMode).also {
                    recognizerInstance = it
                    loadedSignature = signature
                }
                activeTier = chosenTier

                val floatSamples = AudioPreprocess.prepareForWhisper(pcmSamples, sampleRate)

                val createStream = recognizer.javaClass.getMethod("createStream")
                val stream = createStream.invoke(recognizer) ?: return null
                try {
                    val acceptWaveform = stream.javaClass.getMethod(
                        "acceptWaveform",
                        FloatArray::class.java,
                        Int::class.javaPrimitiveType
                    )
                    acceptWaveform.invoke(stream, floatSamples, sampleRate)

                    val decode = recognizer.javaClass.getMethod("decode", stream.javaClass)
                    decode.invoke(recognizer, stream)

                    val getResult = recognizer.javaClass.getMethod("getResult", stream.javaClass)
                    val resultObj = getResult.invoke(recognizer, stream) ?: return null
                    val text = (resultObj.javaClass.getMethod("getText").invoke(resultObj) as? String)
                        ?.trim()
                        .orEmpty()
                    lastError = null
                    text
                } finally {
                    try {
                        stream.javaClass.getMethod("release").invoke(stream)
                    } catch (_: Throwable) {
                        // Safe stream cleanup.
                    }
                }
            } catch (t: Throwable) {
                availability = SttAvailability.INIT_FAILED
                lastError = t.cause?.message ?: t.message ?: t.javaClass.simpleName
                null
            }
        }
    }

    /**
     * Matches sherpa-onnx v2.0.4 Kotlin API:
     * - OfflineWhisperModelConfig(encoder, decoder, language, task, ...)
     * - OfflineModelConfig(whisper, tokens, numThreads, provider, ...)
     * - OfflineRecognizerConfig(modelConfig, ...)
     * - OfflineRecognizer(assetManager: AssetManager? = null, config: OfflineRecognizerConfig)
     */
    private fun initializeViaReflection(
        resolved: WhisperResolvedFiles,
        targetMode: WhisperMode
    ): Any {
        val whisperCls = Class.forName("com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig")
        val whisper = whisperCls.getDeclaredConstructor().newInstance()
        setField(whisperCls, whisper, "encoder", resolved.encoderFile!!.absolutePath)
        setField(whisperCls, whisper, "decoder", resolved.decoderFile!!.absolutePath)
        setField(whisperCls, whisper, "language", targetMode.language)
        setField(whisperCls, whisper, "task", targetMode.task)

        val modelCfgCls = Class.forName("com.k2fsa.sherpa.onnx.OfflineModelConfig")
        val modelCfg = modelCfgCls.getDeclaredConstructor().newInstance()
        setField(modelCfgCls, modelCfg, "whisper", whisper)
        setField(modelCfgCls, modelCfg, "tokens", resolved.tokensFile!!.absolutePath)
        setField(modelCfgCls, modelCfg, "numThreads", Runtime.getRuntime().availableProcessors().coerceIn(2, 4))
        setField(modelCfgCls, modelCfg, "provider", "cpu")

        val recCfgCls = Class.forName("com.k2fsa.sherpa.onnx.OfflineRecognizerConfig")
        val recCfg = recCfgCls.getDeclaredConstructor().newInstance()
        setField(recCfgCls, recCfg, "modelConfig", modelCfg)

        val recCls = Class.forName("com.k2fsa.sherpa.onnx.OfflineRecognizer")
        val ctor = recCls.getConstructor(AssetManager::class.java, recCfgCls)
        return ctor.newInstance(null, recCfg)
    }

    private fun setField(cls: Class<*>, target: Any, name: String, value: Any) {
        cls.getDeclaredField(name).apply {
            isAccessible = true
            set(target, value)
        }
    }

    fun release() {
        synchronized(lock) {
            releaseLocked()
        }
    }

    private fun releaseLocked() {
        try {
            recognizerInstance?.javaClass?.getMethod("release")?.invoke(recognizerInstance)
        } catch (_: Throwable) {
            // Safe cleanup.
        } finally {
            recognizerInstance = null
            loadedSignature = ""
        }
    }

    companion object {
        private const val INV_32768 = 1.0f / 32768.0f
    }
}
