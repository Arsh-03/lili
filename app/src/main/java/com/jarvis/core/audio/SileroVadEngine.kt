package com.jarvis.core.audio

import android.content.res.AssetManager
import com.jarvis.core.storage.ModelPaths
import java.io.File
import kotlin.math.roundToInt

/**
 * Neural Voice Activity Detection adapter backed by sherpa-onnx v2.0.4 `Vad` + `silero_vad.onnx`.
 *
 * Verified against sherpa-onnx-2.0.4.aar bytecode:
 * - `SileroVadModelConfig()` + setModel/setThreshold/setMinSilenceDuration/setMinSpeechDuration/setWindowSize/setMaxSpeechDuration
 * - `VadModelConfig()` + setSileroVadModelConfig/setSampleRate/setNumThreads/setProvider/setDebug
 * - `Vad(AssetManager?, VadModelConfig)`
 * - `acceptWaveform(float[])` in exact 512-sample windows (32 ms at 16 kHz)
 * - `empty()`, `front().getSamples()`, `pop()`, `isSpeechDetected()`, `reset()`, `release()`
 */
class SileroVadEngine(
    private val vadDir: File,
    private val sampleRate: Int = VadChunker.SAMPLE_RATE_HZ,
    private val threshold: Float = 0.40f,
    private val minSilenceDurationSec: Float = 0.60f,
    private val minSpeechDurationSec: Float = 0.15f,
    private val maxSpeechDurationSec: Float = 8.0f
) {
    private val lock = Any()
    private var vadInstance: Any? = null
    private var loadedModelPath: String = ""
    private var initFailedForPath: String = ""

    // Carry-over buffer so arbitrary AudioRecord frame sizes (e.g. 1600) align to Silero's 512-sample windows.
    private val pendingSamples = FloatArray(WINDOW_SIZE)
    private var pendingCount = 0

    @Volatile
    var lastError: String? = null
        private set

    fun isModelPresent(): Boolean = ModelPaths.resolveVadModelFile(vadDir) != null

    fun isReady(): Boolean = synchronized(lock) {
        isSherpaVadPresent() && isModelPresent() && vadInstance != null
    }

    /**
     * Lazy-loads Silero VAD when `silero_vad.onnx` exists in `files/models/vad/`.
     * Returns true if ready to process audio frames, false to fall back to RMS [VadChunker].
     */
    fun ensureLoaded(): Boolean = synchronized(lock) {
        val modelFile = ModelPaths.resolveVadModelFile(vadDir) ?: run {
            if (vadInstance != null) releaseLocked()
            return false
        }
        val path = modelFile.absolutePath
        if (vadInstance != null && loadedModelPath == path) return true
        if (initFailedForPath == path) return false
        if (!isSherpaVadPresent()) {
            lastError = "sherpa-onnx Vad class missing"
            initFailedForPath = path
            return false
        }

        return try {
            releaseLocked()
            val instance = initViaReflection(path)
            vadInstance = instance
            loadedModelPath = path
            initFailedForPath = ""
            lastError = null
            true
        } catch (t: Throwable) {
            lastError = t.cause?.message ?: t.message ?: t.javaClass.simpleName
            initFailedForPath = path
            vadInstance = null
            false
        }
    }

    /**
     * Invalidates any cached failure state after a new model file is imported.
     */
    fun onModelImported() {
        synchronized(lock) {
            initFailedForPath = ""
            lastError = null
            releaseLocked()
        }
    }

    /**
     * Feeds a mono PCM-16 frame into Silero VAD in 512-sample windows.
     * Returns zero or more completed speech chunks as PCM-16 [ShortArray]s.
     */
    fun processFrame(frame: ShortArray, count: Int = frame.size): List<ShortArray> {
        if (count <= 0) return emptyList()
        val safeCount = count.coerceAtMost(frame.size)
        synchronized(lock) {
            val vad = vadInstance ?: return emptyList()
            val emitted = mutableListOf<ShortArray>()
            var offset = 0
            while (offset < safeCount) {
                val needed = WINDOW_SIZE - pendingCount
                val toCopy = needed.coerceAtMost(safeCount - offset)
                for (i in 0 until toCopy) {
                    pendingSamples[pendingCount + i] = frame[offset + i].toFloat() * INV_32768
                }
                pendingCount += toCopy
                offset += toCopy

                if (pendingCount == WINDOW_SIZE) {
                    try {
                        val accept = vad.javaClass.getMethod("acceptWaveform", FloatArray::class.java)
                        accept.invoke(vad, pendingSamples)
                        drainSegments(vad, emitted)
                    } catch (t: Throwable) {
                        lastError = t.cause?.message ?: t.message ?: t.javaClass.simpleName
                    } finally {
                        pendingCount = 0
                    }
                }
            }
            return emitted
        }
    }

    fun isSpeechDetected(): Boolean = synchronized(lock) {
        val vad = vadInstance ?: return false
        return try {
            vad.javaClass.getMethod("isSpeechDetected").invoke(vad) as? Boolean ?: false
        } catch (_: Throwable) {
            false
        }
    }

    fun reset() {
        synchronized(lock) {
            pendingCount = 0
            try {
                vadInstance?.javaClass?.getMethod("reset")?.invoke(vadInstance)
            } catch (_: Throwable) {
                // Safe reset.
            }
        }
    }

    fun release() {
        synchronized(lock) {
            releaseLocked()
        }
    }

    private fun drainSegments(vad: Any, out: MutableList<ShortArray>) {
        val emptyMethod = vad.javaClass.getMethod("empty")
        val frontMethod = vad.javaClass.getMethod("front")
        val popMethod = vad.javaClass.getMethod("pop")

        while (!(emptyMethod.invoke(vad) as Boolean)) {
            val seg = frontMethod.invoke(vad)
            popMethod.invoke(vad)
            val floats = seg?.javaClass?.getMethod("getSamples")?.invoke(seg) as? FloatArray
            if (floats != null && floats.isNotEmpty()) {
                val maxSamples = floats.size.coerceAtMost(VadChunker.HARD_MAX_SAMPLES)
                val pcm = ShortArray(maxSamples) { i ->
                    (floats[i].coerceIn(-1.0f, 1.0f) * 32767.0f).roundToInt().toShort()
                }
                out.add(pcm)
            }
        }
    }

    private fun initViaReflection(modelPath: String): Any {
        val sileroCls = Class.forName("com.k2fsa.sherpa.onnx.SileroVadModelConfig")
        val silero = sileroCls.getDeclaredConstructor().newInstance()
        sileroCls.getMethod("setModel", String::class.java).invoke(silero, modelPath)
        sileroCls.getMethod("setThreshold", Float::class.javaPrimitiveType).invoke(silero, threshold)
        sileroCls.getMethod("setMinSilenceDuration", Float::class.javaPrimitiveType)
            .invoke(silero, minSilenceDurationSec)
        sileroCls.getMethod("setMinSpeechDuration", Float::class.javaPrimitiveType)
            .invoke(silero, minSpeechDurationSec)
        sileroCls.getMethod("setWindowSize", Int::class.javaPrimitiveType).invoke(silero, WINDOW_SIZE)
        sileroCls.getMethod("setMaxSpeechDuration", Float::class.javaPrimitiveType)
            .invoke(silero, maxSpeechDurationSec)

        val vadCfgCls = Class.forName("com.k2fsa.sherpa.onnx.VadModelConfig")
        val vadCfg = vadCfgCls.getDeclaredConstructor().newInstance()
        vadCfgCls.getMethod("setSileroVadModelConfig", sileroCls).invoke(vadCfg, silero)
        vadCfgCls.getMethod("setSampleRate", Int::class.javaPrimitiveType).invoke(vadCfg, sampleRate)
        vadCfgCls.getMethod("setNumThreads", Int::class.javaPrimitiveType).invoke(vadCfg, 1)
        vadCfgCls.getMethod("setProvider", String::class.java).invoke(vadCfg, "cpu")
        vadCfgCls.getMethod("setDebug", Boolean::class.javaPrimitiveType).invoke(vadCfg, false)

        val vadCls = Class.forName("com.k2fsa.sherpa.onnx.Vad")
        val ctor = vadCls.getConstructor(AssetManager::class.java, vadCfgCls)
        return ctor.newInstance(null, vadCfg)
    }

    private fun releaseLocked() {
        pendingCount = 0
        try {
            vadInstance?.javaClass?.getMethod("release")?.invoke(vadInstance)
        } catch (_: Throwable) {
            // Safe cleanup.
        } finally {
            vadInstance = null
            loadedModelPath = ""
        }
    }

    private fun isSherpaVadPresent(): Boolean = try {
        Class.forName("com.k2fsa.sherpa.onnx.Vad")
        true
    } catch (_: ClassNotFoundException) {
        false
    }

    companion object {
        const val WINDOW_SIZE = 512
        private const val INV_32768 = 1.0f / 32768.0f
    }
}
