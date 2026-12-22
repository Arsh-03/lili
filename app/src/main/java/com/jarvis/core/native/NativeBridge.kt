package com.jarvis.core.native

import org.json.JSONObject

data class EngineStatus(
    val cactusLinked: Boolean,
    val telemetryDisabled: Boolean,
    val fallbackLoaded: Boolean,
    val rssMb: Double,
    val status: String
)

data class ModelInitResult(
    val ok: Boolean,
    val cactusLinked: Boolean,
    val whistleFilePresent: Boolean,
    val mirageFilePresent: Boolean,
    val needleFilePresent: Boolean,
    val whistleLoaded: Boolean,
    val mirageLoaded: Boolean,
    val needleLoaded: Boolean,
    val peakRamMb: Double,
    val errorCode: String? = null
)

/**
 * Thread-safe JNI gateway to libcactus.a (libjarvis_jni.so).
 * Strictly reports real engine/file state — never fabricates AI output.
 */
object NativeBridge {
    const val DEFAULT_MODELS_DIR = "/sdcard/JarvisModels"

    private val libraryLoaded: Boolean = try {
        System.loadLibrary("jarvis_jni")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    fun isLibraryLoaded(): Boolean = libraryLoaded

    external fun getEngineStatus(): String
    external fun getNativeMemoryMb(): Double
    external fun initModels(modelsDir: String): String
    external fun transcribeAudio(pcmSamples: ShortArray, sampleRate: Int): String
    external fun analyzeFrame(rgbaBytes: ByteArray, width: Int, height: Int, query: String): String
    external fun routeCommand(transcript: String, screenJson: String, toolsJson: String): String
    external fun loadFallbackModel(
        modelPath: String,
        maxContext: Int,
        useMmap: Boolean,
        useMlock: Boolean,
        numThreads: Int
    ): Boolean
    external fun generateFallback(prompt: String, maxTokens: Int): String
    external fun unloadFallbackModel(): Boolean

    fun readStatus(): EngineStatus {
        if (!libraryLoaded) {
            return EngineStatus(
                cactusLinked = false,
                telemetryDisabled = true,
                fallbackLoaded = false,
                rssMb = -1.0,
                status = "JNI_LIB_NOT_LOADED"
            )
        }
        val json = JSONObject(getEngineStatus())
        return EngineStatus(
            cactusLinked = json.optBoolean("cactus_linked", false),
            telemetryDisabled = json.optBoolean("telemetry_disabled", true),
            fallbackLoaded = json.optBoolean("fallback_loaded", false),
            rssMb = json.optDouble("rss_mb", -1.0),
            status = json.optString("status", "UNKNOWN")
        )
    }

    fun initializeModels(modelsDir: String = DEFAULT_MODELS_DIR): ModelInitResult {
        if (!libraryLoaded) {
            return ModelInitResult(
                ok = false,
                cactusLinked = false,
                whistleFilePresent = false,
                mirageFilePresent = false,
                needleFilePresent = false,
                whistleLoaded = false,
                mirageLoaded = false,
                needleLoaded = false,
                peakRamMb = -1.0,
                errorCode = "JNI_LIB_NOT_LOADED"
            )
        }
        val json = JSONObject(initModels(modelsDir))
        return ModelInitResult(
            ok = json.optBoolean("ok", false),
            cactusLinked = json.optBoolean("cactus_linked", false),
            whistleFilePresent = json.optBoolean("whistle_file", false),
            mirageFilePresent = json.optBoolean("mirage_file", false),
            needleFilePresent = json.optBoolean("needle_file", false),
            whistleLoaded = json.optBoolean("whistle_loaded", false),
            mirageLoaded = json.optBoolean("mirage_loaded", false),
            needleLoaded = json.optBoolean("needle_loaded", false),
            peakRamMb = json.optDouble("peak_ram_mb", -1.0),
            errorCode = if (json.has("error_code")) json.optString("error_code") else null
        )
    }
}
