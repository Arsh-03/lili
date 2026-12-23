package com.jarvis.core.audio

import android.content.Context
import android.content.res.AssetManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.jarvis.core.storage.KokoroResolvedFiles
import com.jarvis.core.storage.ModelPaths
import java.io.File

enum class TtsAvailability {
    READY,
    MISSING_SHERPA_AAR,
    MISSING_KOKORO_MODEL_FILES,
    INIT_FAILED
}

/**
 * Offline Kokoro-82M TTS adapter backed by sherpa-onnx v2.0.4 (when AAR is present in app/libs/).
 * Uses app-private `<filesDir>/models/kokoro` so zero external storage permissions are required.
 * Strictly honest about availability and initialization errors — never fakes synthesized audio.
 */
class KokoroTtsEngine(
    private val context: Context,
    private val modelDir: File = ModelPaths.kokoroDir(context.filesDir)
) {
    private val lock = Any()

    @Volatile
    private var availability: TtsAvailability = checkAvailability()

    @Volatile
    var lastError: String? = null
        private set

    private var offlineTtsInstance: Any? = null

    fun getAvailability(): TtsAvailability = availability

    fun getModelDir(): File = modelDir

    fun missingItems(): List<String> = ModelPaths.resolveKokoroFiles(modelDir).missingItems()

    fun checkAvailability(): TtsAvailability {
        val sherpaPresent = try {
            Class.forName("com.k2fsa.sherpa.onnx.OfflineTts")
            true
        } catch (_: ClassNotFoundException) {
            false
        }
        if (!sherpaPresent) return TtsAvailability.MISSING_SHERPA_AAR

        val resolved = ModelPaths.resolveKokoroFiles(modelDir)
        return if (resolved.isReady) {
            TtsAvailability.READY
        } else {
            TtsAvailability.MISSING_KOKORO_MODEL_FILES
        }
    }

    /**
     * Synthesizes & plays speech locally at the model's reported sample rate (24 kHz for Kokoro).
     * Returns false (never silently fakes success) when unavailable or initialization fails.
     */
    fun speak(text: String, speakerId: Int = 0, speed: Float = 1.0f): Boolean {
        if (text.isBlank()) return false
        synchronized(lock) {
            availability = checkAvailability()
            if (availability != TtsAvailability.READY) {
                lastError = if (availability == TtsAvailability.MISSING_KOKORO_MODEL_FILES) {
                    "Missing: ${missingItems().joinToString(", ")}"
                } else {
                    "sherpa-onnx AAR missing"
                }
                return false
            }

            return try {
                val resolved = ModelPaths.resolveKokoroFiles(modelDir)
                val tts = offlineTtsInstance ?: initializeViaReflection(resolved).also {
                    offlineTtsInstance = it
                } ?: run {
                    availability = TtsAvailability.INIT_FAILED
                    lastError = "OfflineTts initialization returned null."
                    return false
                }

                val generate = tts.javaClass.getMethod(
                    "generate",
                    String::class.java,
                    Int::class.javaPrimitiveType,
                    Float::class.javaPrimitiveType
                )
                val generated = generate.invoke(tts, text, speakerId, speed) ?: return false
                val samples = generated.javaClass.getMethod("getSamples").invoke(generated) as? FloatArray
                    ?: return false
                val sampleRate = (generated.javaClass.getMethod("getSampleRate").invoke(generated) as? Int)
                    ?: 24000

                playPcmFloat(samples, sampleRate)
                lastError = null
                true
            } catch (t: Throwable) {
                availability = TtsAvailability.INIT_FAILED
                lastError = t.cause?.message ?: t.message ?: t.javaClass.simpleName
                false
            }
        }
    }

    /**
     * Matches sherpa-onnx v2.0.4 Kotlin API:
     * - OfflineTtsKokoroModelConfig(model, voices, tokens, dataDir, lexicon, lang, dictDir, lengthScale)
     * - OfflineTts(assetManager: AssetManager? = null, config: OfflineTtsConfig)
     */
    private fun initializeViaReflection(resolved: KokoroResolvedFiles): Any? {
        val kokoroCls = Class.forName("com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig")
        val kokoro = kokoroCls.getDeclaredConstructor().newInstance()
        setField(kokoroCls, kokoro, "model", resolved.modelFile!!.absolutePath)
        setField(kokoroCls, kokoro, "voices", resolved.voicesFile!!.absolutePath)
        setField(kokoroCls, kokoro, "tokens", resolved.tokensFile!!.absolutePath)
        if (resolved.espeakDataDir != null) {
            setField(kokoroCls, kokoro, "dataDir", resolved.espeakDataDir.absolutePath)
        }
        if (resolved.lexiconFile != null) {
            setField(kokoroCls, kokoro, "lexicon", resolved.lexiconFile.absolutePath)
        }

        val modelCfgCls = Class.forName("com.k2fsa.sherpa.onnx.OfflineTtsModelConfig")
        val modelCfg = modelCfgCls.getDeclaredConstructor().newInstance()
        setField(modelCfgCls, modelCfg, "kokoro", kokoro)
        setField(modelCfgCls, modelCfg, "numThreads", 2)
        setField(modelCfgCls, modelCfg, "provider", "cpu")

        val ttsCfgCls = Class.forName("com.k2fsa.sherpa.onnx.OfflineTtsConfig")
        val ttsCfg = ttsCfgCls.getDeclaredConstructor().newInstance()
        setField(ttsCfgCls, ttsCfg, "model", modelCfg)

        val ttsCls = Class.forName("com.k2fsa.sherpa.onnx.OfflineTts")
        val ctor = ttsCls.getConstructor(AssetManager::class.java, ttsCfgCls)
        return ctor.newInstance(null, ttsCfg)
    }

    private fun setField(cls: Class<*>, target: Any, name: String, value: Any) {
        cls.getDeclaredField(name).apply {
            isAccessible = true
            set(target, value)
        }
    }

    private fun playPcmFloat(samples: FloatArray, sampleRate: Int) {
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_FLOAT
        )
        val byteSize = (samples.size * 4).coerceAtLeast(minBuf)
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(byteSize)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()

        try {
            track.write(samples, 0, samples.size, AudioTrack.WRITE_BLOCKING)
            track.play()
            val durationMs = ((samples.size.toDouble() / sampleRate.toDouble()) * 1000.0).toLong()
            Thread.sleep(durationMs.coerceAtLeast(50L))
            track.stop()
        } finally {
            track.release()
        }
    }

    fun release() {
        synchronized(lock) {
            try {
                val instance = offlineTtsInstance ?: return
                val method = instance.javaClass.methods.firstOrNull {
                    it.name == "release" || it.name == "free"
                }
                method?.invoke(instance)
            } catch (_: Throwable) {
                // Safe cleanup.
            } finally {
                offlineTtsInstance = null
            }
        }
    }
}
