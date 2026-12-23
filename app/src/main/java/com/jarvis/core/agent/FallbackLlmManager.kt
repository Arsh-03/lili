package com.jarvis.core.agent

import com.jarvis.core.native.NativeBridge
import com.jarvis.core.storage.ModelPaths
import com.jarvis.core.vision.CameraSessionController
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class FallbackConfig(
    val modelPath: String = DEFAULT_MODEL_PATH,
    val maxContext: Int = 2048,
    val useMmap: Boolean = true,
    val useMlock: Boolean = false,
    val numThreads: Int = 4,
    val idleUnloadMs: Long = 60_000L
) {
    companion object {
        // Legacy fallback constant kept for backwards compatibility in JVM tests.
        // On Android, pass defaultModelPath(context.filesDir) to avoid scoped-storage blocks.
        const val DEFAULT_MODEL_PATH = "/sdcard/JarvisModels/fallback/qwen3.5-2b-int4.cact"

        fun defaultModelPath(filesDir: File): String =
            ModelPaths.defaultFallbackModelFile(filesDir).absolutePath

        // Compact multilingual system hint kept short for the 2,048-token cap.
        const val DIALECT_SYSTEM_PROMPT =
            "The user speaks informal Belgaum Hindi (Dakhni/Hindi mixed with Marathi, Kannada, and English). Interpret intent and map to the closest tool call."
    }
}

/**
 * Abstract backend so FallbackLlmManager can be unit-tested on JVM without native libs.
 */
interface FallbackRuntime {
    fun load(config: FallbackConfig): Boolean
    fun generate(prompt: String, maxTokens: Int): String
    fun unload(): Boolean
}

class NativeFallbackRuntime : FallbackRuntime {
    override fun load(config: FallbackConfig): Boolean {
        if (!NativeBridge.isLibraryLoaded()) return false
        return NativeBridge.loadFallbackModel(
            modelPath = config.modelPath,
            maxContext = config.maxContext.coerceAtMost(2048),
            useMmap = config.useMmap,
            useMlock = config.useMlock,
            numThreads = config.numThreads
        )
    }

    override fun generate(prompt: String, maxTokens: Int): String {
        if (!NativeBridge.isLibraryLoaded()) {
            return """{"ok":false,"error_code":"ENGINE_NOT_LINKED","message":"libjarvis_jni.so not loaded."}"""
        }
        return NativeBridge.generateFallback(prompt, maxTokens)
    }

    override fun unload(): Boolean {
        if (!NativeBridge.isLibraryLoaded()) return true
        return NativeBridge.unloadFallbackModel()
    }
}

data class FallbackState(
    val isLoaded: Boolean = false,
    val modelPath: String = FallbackConfig.DEFAULT_MODEL_PATH,
    val lastStatus: String = "IDLE_UNLOADED"
)

/**
 * Lazy-loaded deep reasoning fallback (Qwen 3.5-2B int4 default / Gemma 4 E2B int4 optional).
 * Enforces:
 * 1. Sequential Camera Handoff (closes CameraX ISP before loading weights).
 * 2. Memory headroom gate (8 GB RAM safe).
 * 3. use_mmap=true, use_mlock=false, maxContext=2048.
 * 4. 60-second idle auto-unload + GC trigger.
 */
class FallbackLlmManager(
    private val cameraController: CameraSessionController,
    private val hasMemoryHeadroom: () -> Boolean,
    private val runtime: FallbackRuntime = NativeFallbackRuntime(),
    private val config: FallbackConfig = FallbackConfig(),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val onGcHint: () -> Unit = { System.gc() },
    private val dialectNormalizer: DialectNormalizer? = null
) {
    private val mutex = Mutex()
    private var idleJob: Job? = null
    private var loaded = false

    private val _state = MutableStateFlow(FallbackState(modelPath = config.modelPath))
    val state: StateFlow<FallbackState> = _state.asStateFlow()

    suspend fun generate(prompt: String, maxTokens: Int = 256): String = mutex.withLock {
        idleJob?.cancel()

        // Step 1: Always close CameraX ISP session BEFORE loading fallback weights.
        cameraController.closeCameraSession()

        // Step 2: Check RAM headroom if not yet loaded.
        if (!loaded) {
            if (!hasMemoryHeadroom()) {
                _state.value = _state.value.copy(lastStatus = "BLOCKED_LOW_MEMORY")
                return@withLock """{"ok":false,"error_code":"LOW_MEMORY_HEADROOM","message":"Insufficient RAM to safely load fallback model."}"""
            }

            val safeConfig = config.copy(
                maxContext = config.maxContext.coerceAtMost(2048),
                useMmap = true,
                useMlock = false
            )
            val ok = runtime.load(safeConfig)
            if (!ok) {
                val missing = !File(safeConfig.modelPath).exists()
                _state.value = FallbackState(
                    isLoaded = false,
                    modelPath = safeConfig.modelPath,
                    lastStatus = if (missing) "NOT_IMPORTED" else "LOAD_FAILED"
                )
                return@withLock if (missing) {
                    """{"ok":false,"error_code":"NO_FALLBACK_MODEL","message":"No fallback LLM imported yet. Try a simpler command or import a .cact fallback model in Deep Brain."}"""
                } else {
                    """{"ok":false,"error_code":"FALLBACK_LOAD_FAILED","message":"Could not load fallback model at ${safeConfig.modelPath}."}"""
                }
            }
            loaded = true
            _state.value = FallbackState(
                isLoaded = true,
                modelPath = safeConfig.modelPath,
                lastStatus = "LOADED"
            )
        }

        // Step 3: Run generation with compact dialect-aware instruction.
        val preparedPrompt = buildDialectAwarePrompt(prompt)
        val result = runtime.generate(preparedPrompt, maxTokens.coerceAtMost(512))

        // Step 4: Arm 60s idle auto-unload timer.
        scheduleIdleUnloadLocked()
        return@withLock result
    }

    /**
     * Prepends the compact Belgaum Hindi / code-mixed intent instruction while staying tiny.
     */
    fun buildDialectAwarePrompt(userPrompt: String): String {
        val trimmed = userPrompt.trim()
        return "${FallbackConfig.DIALECT_SYSTEM_PROMPT}\nUser: $trimmed"
    }

    /**
     * Offline learning loop: cache a newly resolved slang phrase -> canonical English command
     * so future invocations resolve on the resident Needle 3 tier without loading the fallback LLM.
     */
    fun recordResolvedAlias(spokenPhrase: String, canonicalCommand: String) {
        dialectNormalizer?.learnAlias(spokenPhrase, canonicalCommand)
    }

    suspend fun unloadNow() = mutex.withLock {
        idleJob?.cancel()
        idleJob = null
        if (loaded) {
            runtime.unload()
            loaded = false
            onGcHint()
        }
        _state.value = FallbackState(
            isLoaded = false,
            modelPath = config.modelPath,
            lastStatus = "IDLE_UNLOADED"
        )
    }

    private fun scheduleIdleUnloadLocked() {
        idleJob?.cancel()
        idleJob = scope.launch {
            delay(config.idleUnloadMs)
            unloadNow()
        }
    }
}
