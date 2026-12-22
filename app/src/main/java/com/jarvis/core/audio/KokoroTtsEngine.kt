package com.jarvis.core.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.io.File

enum class TtsAvailability {
    READY,
    MISSING_SHERPA_AAR,
    MISSING_KOKORO_MODEL_FILES,
    INIT_FAILED
}

/**
 * Offline Kokoro-82M TTS adapter backed by sherpa-onnx (if AAR is present in app/libs/).
 * Strictly honest about availability — never fakes synthesized audio.
 */
class KokoroTtsEngine(
    private val context: Context,
    private val modelDir: File = File("/sdcard/JarvisModels/kokoro")
) {
    private var availability: TtsAvailability = checkAvailability()
    private var offlineTtsInstance: Any? = null

    fun getAvailability(): TtsAvailability = availability

    fun checkAvailability(): TtsAvailability {
        val sherpaPresent = try {
            Class.forName("com.k2fsa.sherpa.onnx.OfflineTts")
            true
        } catch (_: ClassNotFoundException) {
            false
        }
        if (!sherpaPresent) return TtsAvailability.MISSING_SHERPA_AAR

        val required = listOf("model.int8.onnx", "voices.bin", "tokens.txt", "espeak-ng-data")
        val hasAll = required.all { File(modelDir, it).exists() }
        return if (hasAll) TtsAvailability.READY else TtsAvailability.MISSING_KOKORO_MODEL_FILES
    }

    /**
     * Synthesizes & plays speech locally at 24 kHz when sherpa-onnx + Kokoro files exist.
     * Returns false (never silently fakes success) when unavailable.
     */
    fun speak(text: String, speakerId: Int = 0, speed: Float = 1.0f): Boolean {
        availability = checkAvailability()
        if (availability != TtsAvailability.READY || text.isBlank()) return false

        return try {
            val tts = offlineTtsInstance ?: initializeViaReflection().also {
                offlineTtsInstance = it
            } ?: run {
                availability = TtsAvailability.INIT_FAILED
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
            true
        } catch (_: Throwable) {
            availability = TtsAvailability.INIT_FAILED
            false
        }
    }

    private fun initializeViaReflection(): Any? {
        val kokoroCls = Class.forName("com.k2fsa.sherpa.onnx.OfflineKokoroModelConfig")
        val kokoro = kokoroCls.getConstructor(
            String::class.java, String::class.java, String::class.java, String::class.java
        ).newInstance(
            File(modelDir, "model.int8.onnx").absolutePath,
            File(modelDir, "voices.bin").absolutePath,
            File(modelDir, "tokens.txt").absolutePath,
            File(modelDir, "espeak-ng-data").absolutePath
        )

        val modelCfgCls = Class.forName("com.k2fsa.sherpa.onnx.OfflineTtsModelConfig")
        val modelCfg = modelCfgCls.getDeclaredConstructor().newInstance()
        modelCfgCls.getDeclaredField("kokoro").apply { isAccessible = true; set(modelCfg, kokoro) }
        modelCfgCls.getDeclaredField("numThreads").apply { isAccessible = true; set(modelCfg, 2) }
        modelCfgCls.getDeclaredField("provider").apply { isAccessible = true; set(modelCfg, "cpu") }

        val ttsCfgCls = Class.forName("com.k2fsa.sherpa.onnx.OfflineTtsConfig")
        val ttsCfg = ttsCfgCls.getDeclaredConstructor().newInstance()
        ttsCfgCls.getDeclaredField("model").apply { isAccessible = true; set(ttsCfg, modelCfg) }

        val ttsCls = Class.forName("com.k2fsa.sherpa.onnx.OfflineTts")
        return ttsCls.getConstructor(Context::class.java, ttsCfgCls).newInstance(context, ttsCfg)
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

        track.write(samples, 0, samples.size, AudioTrack.WRITE_BLOCKING)
        track.play()
        // Wait briefly for playback to complete before releasing track cleanly.
        val durationMs = ((samples.size.toDouble() / sampleRate.toDouble()) * 1000.0).toLong()
        Thread.sleep(durationMs.coerceAtLeast(50L))
        track.stop()
        track.release()
    }

    fun release() {
        try {
            offlineTtsInstance?.javaClass?.getMethod("release")?.invoke(offlineTtsInstance)
        } catch (_: Throwable) {
            // Safe cleanup.
        } finally {
            offlineTtsInstance = null
        }
    }
}
