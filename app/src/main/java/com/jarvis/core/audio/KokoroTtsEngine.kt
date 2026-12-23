package com.jarvis.core.audio

import android.content.Context
import android.content.res.AssetManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.jarvis.core.storage.KokoroResolvedFiles
import com.jarvis.core.storage.ModelPaths
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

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
    private val modelDir: File = ModelPaths.kokoroDir(context.filesDir),
    private val defaultSpeakerIdProvider: () -> Int = { 0 },
    private val defaultSpeedProvider: () -> Float = { 1.0f },
    var onSpeakingChanged: ((Boolean) -> Unit)? = null
) {
    private val lock = Any()
    private val trackLock = Any()

    @Volatile
    private var availability: TtsAvailability = checkAvailability()

    @Volatile
    var lastError: String? = null
        private set

    @Volatile
    var isSpeaking: Boolean = false
        private set

    @Volatile
    private var stopRequested: Boolean = false

    @Volatile
    private var activeTrack: AudioTrack? = null

    @Volatile
    private var playbackLatch: CountDownLatch? = null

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
    fun speak(
        text: String,
        speakerId: Int = defaultSpeakerIdProvider(),
        speed: Float = defaultSpeedProvider()
    ): Boolean {
        if (text.isBlank()) return false
        val safeSid = speakerId.coerceIn(0, 53)
        val safeSpeed = speed.coerceIn(0.8f, 1.3f)
        stopRequested = false
        synchronized(lock) {
            if (stopRequested) return false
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
                val generated = generate.invoke(tts, text, safeSid, safeSpeed) ?: return false
                if (stopRequested) return false
                val samples = generated.javaClass.getMethod("getSamples").invoke(generated) as? FloatArray
                    ?: run {
                        lastError = "Kokoro returned null audio samples."
                        return false
                    }
                if (samples.isEmpty()) {
                    lastError = "Kokoro generated 0 audio samples."
                    return false
                }
                val sampleRate = (generated.javaClass.getMethod("getSampleRate").invoke(generated) as? Int)
                    ?: 24000

                playPcm16(samples, sampleRate)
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

    /**
     * Converts normalized float samples [-1, 1] to PCM-16 mono, which is supported on
     * virtually every Android AudioTrack HAL (avoiding MODE_STATIC float buffer failures).
     */
    private fun playPcm16(samples: FloatArray, sampleRate: Int) {
        val safeRate = if (sampleRate > 0) sampleRate else 24_000
        val pcm16 = ShortArray(samples.size) { i ->
            val clamped = samples[i].coerceIn(-1.0f, 1.0f)
            (clamped * 32767.0f).toInt().toShort()
        }
        val dataBytes = pcm16.size * 2
        val minBuf = AudioTrack.getMinBufferSize(
            safeRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(safeRate / 10 * 2) // >= 100 ms fallback
        val byteSize = maxOf(dataBytes, minBuf)

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(safeRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(byteSize)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()

        val latch = CountDownLatch(1)
        synchronized(trackLock) {
            if (stopRequested) {
                track.release()
                return
            }
            activeTrack = track
            playbackLatch = latch
        }
        isSpeaking = true
        onSpeakingChanged?.invoke(true)
        try {
            track.write(pcm16, 0, pcm16.size, AudioTrack.WRITE_BLOCKING)
            if (!stopRequested) {
                track.play()
                val durationMs = ((pcm16.size.toDouble() / safeRate.toDouble()) * 1000.0).toLong()
                latch.await(durationMs.coerceAtLeast(50L), TimeUnit.MILLISECONDS)
            }
            try {
                track.stop()
            } catch (_: Throwable) {
                // Already stopped.
            }
        } finally {
            synchronized(trackLock) {
                if (activeTrack === track) activeTrack = null
                if (playbackLatch === latch) playbackLatch = null
            }
            try {
                track.release()
            } catch (_: Throwable) {
                // Safe cleanup.
            }
            isSpeaking = false
            onSpeakingChanged?.invoke(false)
        }
    }

    /**
     * Immediately interrupts active Kokoro speech playback (used for bubble-tap barge-in).
     * Never blocks on [lock] so interruption completes in milliseconds.
     */
    fun stop() {
        stopRequested = true
        val track: AudioTrack?
        val latch: CountDownLatch?
        synchronized(trackLock) {
            track = activeTrack
            latch = playbackLatch
        }
        latch?.countDown()
        if (track != null) {
            try {
                track.pause()
                track.flush()
                track.stop()
            } catch (_: Throwable) {
                // Track may already be stopped/released.
            }
        }
    }

    fun release() {
        stop()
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
