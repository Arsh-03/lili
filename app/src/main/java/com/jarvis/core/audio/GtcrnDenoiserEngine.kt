package com.jarvis.core.audio

import android.content.res.AssetManager
import com.jarvis.core.storage.ModelPaths
import java.io.File
import kotlin.math.roundToInt

/**
 * Pure-Kotlin PCM-16 <-> normalized float conversions for offline speech denoising.
 */
object DenoiserAudioMath {
    private const val INV_32768 = 1.0f / 32768.0f

    fun pcm16ToFloat(pcm: ShortArray): FloatArray {
        if (pcm.isEmpty()) return FloatArray(0)
        return FloatArray(pcm.size) { i -> pcm[i].toFloat() * INV_32768 }
    }

    fun floatToPcm16(samples: FloatArray): ShortArray {
        if (samples.isEmpty()) return ShortArray(0)
        return ShortArray(samples.size) { i ->
            val clamped = samples[i].coerceIn(-1.0f, 1.0f)
            (clamped * 32767.0f).roundToInt().toShort()
        }
    }
}

/**
 * Optional offline neural speech denoiser backed by sherpa-onnx v2.0.4
 * `OfflineSpeechDenoiser` + `gtcrn_simple.onnx` (~530 KB).
 *
 * Verified against sherpa-onnx-2.0.4.aar bytecode:
 * - `OfflineSpeechDenoiserGtcrnModelConfig(String model)`
 * - `OfflineSpeechDenoiserModelConfig()` + setGtcrn / setNumThreads / setProvider
 * - `OfflineSpeechDenoiserConfig()` + setModel
 * - `OfflineSpeechDenoiser(AssetManager?, OfflineSpeechDenoiserConfig)`
 * - `run(float[] samples, int sampleRate): DenoisedAudio` -> `getSamples(): FloatArray`
 * - `release(): void`
 *
 * Degrades cleanly: if the model file is absent or fails to load, [denoise] returns
 * the original PCM chunk untouched.
 */
class GtcrnDenoiserEngine(
    private val denoiserDir: File
) {
    private val lock = Any()
    private var denoiserInstance: Any? = null
    private var loadedModelPath: String = ""
    private var initFailedForPath: String = ""

    @Volatile
    var lastError: String? = null
        private set

    fun isModelPresent(): Boolean = ModelPaths.resolveDenoiserModelFile(denoiserDir) != null

    fun activeModelName(): String = ModelPaths.resolveDenoiserModelFile(denoiserDir)?.name ?: "none"

    fun isReady(): Boolean = synchronized(lock) {
        isSherpaDenoiserPresent() && isModelPresent() && denoiserInstance != null
    }

    fun ensureLoaded(): Boolean = synchronized(lock) {
        val modelFile = ModelPaths.resolveDenoiserModelFile(denoiserDir) ?: run {
            if (denoiserInstance != null) releaseLocked()
            return false
        }
        val path = modelFile.absolutePath
        if (denoiserInstance != null && loadedModelPath == path) return true
        if (initFailedForPath == path) return false
        if (!isSherpaDenoiserPresent()) {
            lastError = "sherpa-onnx OfflineSpeechDenoiser class missing"
            initFailedForPath = path
            return false
        }
        return try {
            releaseLocked()
            val instance = initViaReflection(path)
            denoiserInstance = instance
            loadedModelPath = path
            initFailedForPath = ""
            lastError = null
            true
        } catch (t: Throwable) {
            lastError = t.cause?.message ?: t.message ?: t.javaClass.simpleName
            initFailedForPath = path
            denoiserInstance = null
            false
        }
    }

    /**
     * Runs GTCRN speech enhancement on a mono PCM-16 speech chunk before STT.
     * Falls back cleanly to [pcmChunk] if absent, unavailable, or on any runtime error.
     */
    fun denoise(pcmChunk: ShortArray, sampleRate: Int): ShortArray {
        if (pcmChunk.isEmpty() || sampleRate <= 0) return pcmChunk
        if (!ensureLoaded()) return pcmChunk
        return synchronized(lock) {
            val denoiser = denoiserInstance ?: return pcmChunk
            try {
                val input = DenoiserAudioMath.pcm16ToFloat(pcmChunk)
                val runMethod = denoiser.javaClass.getMethod(
                    "run",
                    FloatArray::class.java,
                    Int::class.javaPrimitiveType
                )
                val result = runMethod.invoke(denoiser, input, sampleRate) ?: return pcmChunk
                val outSamples = result.javaClass.getMethod("getSamples").invoke(result) as? FloatArray
                if (outSamples == null || outSamples.isEmpty()) {
                    pcmChunk
                } else {
                    DenoiserAudioMath.floatToPcm16(outSamples)
                }
            } catch (t: Throwable) {
                lastError = t.cause?.message ?: t.message ?: t.javaClass.simpleName
                pcmChunk
            }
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

    private fun initViaReflection(modelPath: String): Any {
        val gtcrnCls = Class.forName("com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserGtcrnModelConfig")
        val gtcrn = gtcrnCls.getConstructor(String::class.java).newInstance(modelPath)

        val modelCfgCls = Class.forName("com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserModelConfig")
        val modelCfg = modelCfgCls.getDeclaredConstructor().newInstance()
        modelCfgCls.getMethod("setGtcrn", gtcrnCls).invoke(modelCfg, gtcrn)
        modelCfgCls.getMethod("setNumThreads", Int::class.javaPrimitiveType).invoke(modelCfg, 1)
        modelCfgCls.getMethod("setProvider", String::class.java).invoke(modelCfg, "cpu")

        val cfgCls = Class.forName("com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserConfig")
        val cfg = cfgCls.getDeclaredConstructor().newInstance()
        cfgCls.getMethod("setModel", modelCfgCls).invoke(cfg, modelCfg)

        val denoiserCls = Class.forName("com.k2fsa.sherpa.onnx.OfflineSpeechDenoiser")
        val ctor = denoiserCls.getConstructor(AssetManager::class.java, cfgCls)
        return ctor.newInstance(null, cfg)
    }

    private fun releaseLocked() {
        try {
            denoiserInstance?.javaClass?.getMethod("release")?.invoke(denoiserInstance)
        } catch (_: Throwable) {
            // Safe cleanup.
        } finally {
            denoiserInstance = null
            loadedModelPath = ""
        }
    }

    private fun isSherpaDenoiserPresent(): Boolean = try {
        Class.forName("com.k2fsa.sherpa.onnx.OfflineSpeechDenoiser")
        true
    } catch (_: ClassNotFoundException) {
        false
    }
}
