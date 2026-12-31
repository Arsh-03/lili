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
 * Pure-Kotlin text cleaner for Kokoro phonemizer (strips smart quotes, markdown, and symbols
 * that can cause sherpa-onnx to emit 0 audio samples).
 */
object KokoroTextSanitizer {
    private val NON_SPEECH_CHARS = Regex("[^\\p{L}\\p{N}\\s.,!?;:'\\-]")
    private val MULTI_SPACE = Regex("\\s+")
    private val SPACE_BEFORE_PUNCT = Regex("\\s+([.,!?;:])")

    fun clean(raw: String): String {
        return raw
            .replace('\u2019', '\'')
            .replace('\u2018', '\'')
            .replace('\u201C', '"')
            .replace('\u201D', '"')
            .replace("\u2014", ", ")
            .replace("\u2013", ", ")
            .replace('*', ' ')
            .replace('#', ' ')
            .replace('_', ' ')
            .replace(NON_SPEECH_CHARS, " ")
            .replace(MULTI_SPACE, " ")
            .replace(SPACE_BEFORE_PUNCT, "$1")
            .trim()
    }
}

/**
 * Offline Kokoro-82M TTS adapter backed by sherpa-onnx v2.0.4.
 *
 * Key fixes:
 * - Uses proper Kotlin setters on `OfflineTtsKokoroModelConfig`.
 * - Checks `espeak-ng-data/phontab` before passing `dataDir`.
 * - Automatically clamps `speakerId` to `0 until numSpeakers()`.
 * - Retries alternate valid configs (`dataDir` only, `dataDir + lang=en-us`, `lexicon + lang=en-us`)
 *   when `generate()` returns 0 samples, and reports detailed diagnostics if it still fails.
 */
class KokoroTtsEngine(
    private val context: Context,
    private val modelDir: File = ModelPaths.kokoroDir(context.filesDir),
    private val defaultSpeakerIdProvider: () -> Int = { 0 },
    private val defaultSpeedProvider: () -> Float = { 1.0f },
    var onSpeakingChanged: ((Boolean) -> Unit)? = null
) {
    private data class KokoroAttempt(
        val label: String,
        val useDataDir: Boolean,
        val useLexicon: Boolean,
        val lang: String
    )

    private val lock = Any()
    private val trackLock = Any()

    @Volatile
    private var availability: TtsAvailability = checkAvailability()

    @Volatile
    var lastError: String? = null
        private set

    @Volatile
    var reportedNumSpeakers: Int = 0
        private set

    @Volatile
    var activeConfigLabel: String = ""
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

    fun onModelImported() {
        release()
        synchronized(lock) {
            lastError = null
            activeConfigLabel = ""
            reportedNumSpeakers = 0
            availability = checkAvailability()
        }
    }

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

    fun speak(
        text: String,
        speakerId: Int = defaultSpeakerIdProvider(),
        speed: Float = defaultSpeedProvider()
    ): Boolean {
        val cleanedText = KokoroTextSanitizer.clean(text)
        if (cleanedText.isBlank()) return false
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
                val attempts = buildConfigAttempts(resolved)

                // Fast path: reuse already-working cached instance first.
                offlineTtsInstance?.let { cached ->
                    val out = tryGenerate(cached, cleanedText, speakerId, safeSpeed)
                    if (out != null && out.first.isNotEmpty()) {
                        playPcm16(out.first, out.second)
                        lastError = null
                        return true
                    }
                    // Cached config produced 0 samples; release and try alternate configs.
                    releaseInstanceLocked()
                }

                val errors = mutableListOf<String>()
                for (attempt in attempts) {
                    if (stopRequested) return false
                    try {
                        val candidate = initializeViaReflection(resolved, attempt) ?: continue
                        val spkCount = queryNumSpeakers(candidate)
                        val out = tryGenerate(candidate, cleanedText, speakerId, safeSpeed)
                        if (out != null && out.first.isNotEmpty()) {
                            offlineTtsInstance = candidate
                            reportedNumSpeakers = spkCount
                            activeConfigLabel = attempt.label
                            playPcm16(out.first, out.second)
                            lastError = null
                            return true
                        }
                        errors.add("${attempt.label}: 0 samples (spk=$spkCount)")
                        releaseRawInstance(candidate)
                    } catch (t: Throwable) {
                        val msg = t.cause?.message ?: t.message ?: t.javaClass.simpleName
                        errors.add("${attempt.label}: $msg")
                    }
                }

                val diag = buildDiagnosticSummary(resolved, errors)
                lastError = diag
                false
            } catch (t: Throwable) {
                availability = TtsAvailability.INIT_FAILED
                lastError = t.cause?.message ?: t.message ?: t.javaClass.simpleName
                false
            }
        }
    }

    private fun buildConfigAttempts(resolved: KokoroResolvedFiles): List<KokoroAttempt> {
        val list = mutableListOf<KokoroAttempt>()
        val hasEspeak = resolved.hasPhontab
        val hasLex = resolved.lexiconFile != null
        if (hasEspeak) {
            list.add(KokoroAttempt("espeak", useDataDir = true, useLexicon = false, lang = ""))
            list.add(KokoroAttempt("espeak+en-us", useDataDir = true, useLexicon = false, lang = "en-us"))
        }
        if (hasEspeak && hasLex) {
            list.add(KokoroAttempt("espeak+lexicon", useDataDir = true, useLexicon = true, lang = "en-us"))
        }
        if (hasLex) {
            list.add(KokoroAttempt("lexicon+en-us", useDataDir = false, useLexicon = true, lang = "en-us"))
            list.add(KokoroAttempt("lexicon", useDataDir = false, useLexicon = true, lang = ""))
        }
        return list
    }

    private fun tryGenerate(
        tts: Any,
        text: String,
        requestedSid: Int,
        speed: Float
    ): Pair<FloatArray, Int>? {
        val spkCount = queryNumSpeakers(tts)
        val safeSid = if (spkCount > 0) requestedSid.coerceIn(0, spkCount - 1) else requestedSid.coerceIn(0, 53)
        val generate = tts.javaClass.getMethod(
            "generate",
            String::class.java,
            Int::class.javaPrimitiveType,
            Float::class.javaPrimitiveType
        )
        val generated = generate.invoke(tts, text, safeSid, speed) ?: return null
        if (stopRequested) return null
        val samples = generated.javaClass.getMethod("getSamples").invoke(generated) as? FloatArray
            ?: return null
        val sampleRate = (generated.javaClass.getMethod("getSampleRate").invoke(generated) as? Int)
            ?: 24_000
        return samples to sampleRate
    }

    private fun queryNumSpeakers(tts: Any): Int = try {
        (tts.javaClass.getMethod("numSpeakers").invoke(tts) as? Int) ?: 0
    } catch (_: Throwable) {
        0
    }

    private fun buildDiagnosticSummary(resolved: KokoroResolvedFiles, errors: List<String>): String {
        val model = resolved.modelFile?.name ?: "none"
        val espeak = if (resolved.espeakDataDir != null) "yes" else "no"
        val phontab = if (resolved.hasPhontab) "yes" else "no"
        val lex = resolved.lexiconFile?.name ?: "no"
        val tail = errors.lastOrNull()?.let { " • $it" }.orEmpty()
        return "Kokoro 0 samples (model=$model, espeak=$espeak, phontab=$phontab, lex=$lex)$tail. Re-import full Kokoro .zip."
    }

    /**
     * Matches sherpa-onnx v2.0.4 Kotlin API using setters.
     */
    private fun initializeViaReflection(resolved: KokoroResolvedFiles, attempt: KokoroAttempt): Any? {
        val kokoroCls = Class.forName("com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig")
        val kokoro = kokoroCls.getDeclaredConstructor().newInstance()
        kokoroCls.getMethod("setModel", String::class.java).invoke(kokoro, resolved.modelFile!!.absolutePath)
        kokoroCls.getMethod("setVoices", String::class.java).invoke(kokoro, resolved.voicesFile!!.absolutePath)
        kokoroCls.getMethod("setTokens", String::class.java).invoke(kokoro, resolved.tokensFile!!.absolutePath)
        if (attempt.useDataDir && resolved.espeakDataDir != null) {
            kokoroCls.getMethod("setDataDir", String::class.java).invoke(kokoro, resolved.espeakDataDir.absolutePath)
        }
        if (attempt.useLexicon && resolved.lexiconFile != null) {
            kokoroCls.getMethod("setLexicon", String::class.java).invoke(kokoro, resolved.lexiconFile.absolutePath)
        }
        if (attempt.lang.isNotEmpty()) {
            kokoroCls.getMethod("setLang", String::class.java).invoke(kokoro, attempt.lang)
        }

        val modelCfgCls = Class.forName("com.k2fsa.sherpa.onnx.OfflineTtsModelConfig")
        val modelCfg = modelCfgCls.getDeclaredConstructor().newInstance()
        modelCfgCls.getMethod("setKokoro", kokoroCls).invoke(modelCfg, kokoro)
        modelCfgCls.getMethod("setNumThreads", Int::class.javaPrimitiveType).invoke(modelCfg, 2)
        modelCfgCls.getMethod("setProvider", String::class.java).invoke(modelCfg, "cpu")

        val ttsCfgCls = Class.forName("com.k2fsa.sherpa.onnx.OfflineTtsConfig")
        val ttsCfg = ttsCfgCls.getDeclaredConstructor().newInstance()
        ttsCfgCls.getMethod("setModel", modelCfgCls).invoke(ttsCfg, modelCfg)

        val ttsCls = Class.forName("com.k2fsa.sherpa.onnx.OfflineTts")
        val ctor = ttsCls.getConstructor(AssetManager::class.java, ttsCfgCls)
        return ctor.newInstance(null, ttsCfg)
    }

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
        ).coerceAtLeast(safeRate / 10 * 2)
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
                // Already stopped/released.
            }
        }
    }

    private fun releaseRawInstance(instance: Any) {
        try {
            val method = instance.javaClass.methods.firstOrNull {
                it.name == "release" || it.name == "free"
            }
            method?.invoke(instance)
        } catch (_: Throwable) {
            // Safe cleanup.
        }
    }

    private fun releaseInstanceLocked() {
        val instance = offlineTtsInstance ?: return
        offlineTtsInstance = null
        releaseRawInstance(instance)
    }

    fun release() {
        stop()
        synchronized(lock) {
            releaseInstanceLocked()
        }
    }
}
