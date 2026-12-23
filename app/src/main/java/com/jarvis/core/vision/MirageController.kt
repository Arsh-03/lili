package com.jarvis.core.vision

import android.content.Context
import android.os.Looper
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.jarvis.core.native.NativeBridge
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.lang.ref.WeakReference
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

data class CameraSessionState(
    val isActive: Boolean = false,
    val isAnalyzing: Boolean = false,
    val lastQuery: String = MirageController.DEFAULT_QUERY,
    val lastSummary: String = "",
    val lastResultJson: String = "",
    val lastError: String? = null
)

/**
 * Interface so FallbackLlmManager can enforce Sequential Camera Handoff
 * cleanly and remain 100% unit-testable on JVM.
 */
interface CameraSessionController {
    suspend fun closeCameraSession()
    fun isCameraActive(): Boolean
}

/**
 * Binds CameraX ImageAnalysis to Mirage (~22 MB, 2-bit vision model via JNI).
 * - Packs RGBA frames stride-safely and rotates them upright for accurate OCR/grounding.
 * - Throttles live mode so native g_mutex stays responsive for speech/routing.
 * - Supports one-shot `inspectOnce()` with auto-exposure warm-up that releases ISP RAM afterward.
 * - Ensures `closeCameraSession()` waits for main-thread `unbindAll()` before returning.
 */
class MirageController(
    private val context: Context,
    private val minIntervalMs: Long = 1_500L
) : CameraSessionController {
    private val mutex = Mutex()
    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private val lastAnalyzeAtMs = AtomicLong(0L)
    private val pendingOneShot = AtomicReference<CompletableDeferred<String>?>(null)
    private val oneShotSkipFrames = AtomicInteger(0)
    private val oneShotStartedAtMs = AtomicLong(0L)

    @Volatile
    private var cameraProvider: ProcessCameraProvider? = null

    @Volatile
    private var active: Boolean = false

    @Volatile
    private var currentQuery: String = DEFAULT_QUERY

    @Volatile
    private var attachedOwner: WeakReference<LifecycleOwner>? = null

    private val _state = MutableStateFlow(CameraSessionState())
    val state: StateFlow<CameraSessionState> = _state.asStateFlow()

    override fun isCameraActive(): Boolean = active

    fun attachLifecycleOwner(owner: LifecycleOwner) {
        attachedOwner = WeakReference(owner)
    }

    fun detachLifecycleOwner(owner: LifecycleOwner) {
        if (attachedOwner?.get() === owner) {
            attachedOwner = null
        }
    }

    fun getAttachedLifecycleOwner(): LifecycleOwner? = attachedOwner?.get()

    fun startSession(lifecycleOwner: LifecycleOwner, query: String = currentQuery) {
        currentQuery = query.trim().ifEmpty { DEFAULT_QUERY }
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            try {
                val provider = future.get()
                cameraProvider = provider
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .build()

                analysis.setAnalyzer(analysisExecutor) { image ->
                    analyzeProxy(image)
                }

                provider.unbindAll()
                provider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    analysis
                )
                active = true
                _state.value = _state.value.copy(
                    isActive = true,
                    lastQuery = currentQuery,
                    lastError = null
                )
            } catch (t: Throwable) {
                active = false
                val msg = t.message ?: "CameraX bind failed."
                _state.value = _state.value.copy(
                    isActive = false,
                    isAnalyzing = false,
                    lastError = msg
                )
                pendingOneShot.getAndSet(null)?.complete(
                    """{"ok":false,"error_code":"CAMERA_BIND_FAILED","message":"${msg.replace("\"", "'")}"}"""
                )
            }
        }, ContextCompat.getMainExecutor(context))
    }

    /**
     * Captures and analyzes a single upright camera frame via Mirage.
     * If live vision was stopped, binds briefly to [lifecycleOwner] and releases ISP RAM afterward.
     */
    suspend fun inspectOnce(
        query: String = DEFAULT_QUERY,
        lifecycleOwner: LifecycleOwner? = getAttachedLifecycleOwner(),
        timeoutMs: Long = 8_000L
    ): String {
        val cleanQuery = query.trim().ifEmpty { DEFAULT_QUERY }
        currentQuery = cleanQuery

        if (!NativeBridge.isLibraryLoaded()) {
            val err = """{"ok":false,"error_code":"ENGINE_NOT_LINKED","message":"libjarvis_jni.so is not loaded."}"""
            _state.value = _state.value.copy(lastError = "libjarvis_jni.so is not loaded.", lastSummary = RgbaFrameUtils.summarizeMirageJson(err))
            return err
        }

        val wasActive = active
        if (!wasActive && lifecycleOwner == null) {
            val err = """{"ok":false,"error_code":"NO_LIFECYCLE","message":"Open Lili to capture a camera frame with Mirage."}"""
            _state.value = _state.value.copy(lastError = "Open Lili to capture a camera frame.", lastSummary = RgbaFrameUtils.summarizeMirageJson(err))
            return err
        }

        val deferred = CompletableDeferred<String>()
        pendingOneShot.getAndSet(deferred)?.cancel()

        if (!wasActive && lifecycleOwner != null) {
            oneShotSkipFrames.set(3)
            oneShotStartedAtMs.set(System.currentTimeMillis())
            startSession(lifecycleOwner, cleanQuery)
        } else {
            oneShotSkipFrames.set(0)
            oneShotStartedAtMs.set(0L)
        }

        return try {
            withTimeoutOrNull(timeoutMs) { deferred.await() }
                ?: """{"ok":false,"error_code":"VISION_TIMEOUT","message":"Timed out waiting for camera frame."}"""
                    .also { timeoutJson ->
                        _state.value = _state.value.copy(
                            lastError = "Timed out waiting for camera frame.",
                            lastSummary = RgbaFrameUtils.summarizeMirageJson(timeoutJson)
                        )
                    }
        } finally {
            pendingOneShot.compareAndSet(deferred, null)
            oneShotSkipFrames.set(0)
            if (!wasActive) {
                closeCameraSession()
            }
        }
    }

    /**
     * Sequential Camera Handoff gate: waits for main-thread `unbindAll()` to finish
     * so Camera ISP RAM (400-700 MB) never overlaps with FallbackLlmManager.
     */
    override suspend fun closeCameraSession() = mutex.withLock {
        pendingOneShot.getAndSet(null)?.cancel()
        val provider = cameraProvider
        if (provider != null) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                try {
                    provider.unbindAll()
                } catch (_: Throwable) {
                    // Safe teardown.
                }
            } else {
                suspendCancellableCoroutine { cont ->
                    ContextCompat.getMainExecutor(context).execute {
                        try {
                            provider.unbindAll()
                        } catch (_: Throwable) {
                            // Safe teardown.
                        } finally {
                            if (cont.isActive) cont.resume(Unit)
                        }
                    }
                }
            }
        }
        active = false
        _state.value = _state.value.copy(isActive = false, isAnalyzing = false)
    }

    private fun analyzeProxy(image: ImageProxy) {
        try {
            val oneShot = pendingOneShot.get()
            val now = System.currentTimeMillis()
            if (oneShot == null && now - lastAnalyzeAtMs.get() < minIntervalMs) {
                return
            }

            // Skip initial dark/underexposed frames right after opening CameraX.
            if (oneShot != null) {
                val startedAt = oneShotStartedAtMs.get()
                val elapsedMs = if (startedAt > 0L) now - startedAt else 9_999L
                if (oneShotSkipFrames.get() > 0 && elapsedMs < 900L) {
                    oneShotSkipFrames.decrementAndGet()
                    return
                }
            }

            if (!NativeBridge.isLibraryLoaded()) {
                val err = """{"ok":false,"error_code":"ENGINE_NOT_LINKED","message":"libjarvis_jni.so is not loaded."}"""
                _state.value = _state.value.copy(lastError = "libjarvis_jni.so is not loaded.")
                pendingOneShot.getAndSet(null)?.complete(err)
                return
            }

            val plane = image.planes[0]
            val buffer = plane.buffer
            buffer.rewind()
            val rawBytes = ByteArray(buffer.remaining())
            buffer.get(rawBytes)

            val packed = RgbaFrameUtils.packRgbaTightly(
                src = rawBytes,
                width = image.width,
                height = image.height,
                rowStride = plane.rowStride,
                pixelStride = plane.pixelStride
            )

            // If AE is still near-black on a freshly opened camera, wait briefly for a brighter frame.
            if (oneShot != null) {
                val startedAt = oneShotStartedAtMs.get()
                val elapsedMs = if (startedAt > 0L) now - startedAt else 9_999L
                if (elapsedMs < 1_800L && RgbaFrameUtils.estimateMeanLuma(packed, image.width, image.height) < 8.0) {
                    return
                }
            }

            lastAnalyzeAtMs.set(now)
            _state.value = _state.value.copy(isAnalyzing = true)

            val upright = RgbaFrameUtils.rotateRgba(
                src = packed,
                width = image.width,
                height = image.height,
                rotationDegrees = image.imageInfo.rotationDegrees
            )
            val resized = RgbaFrameUtils.centerCropResizeSquareRgba(
                src = upright.bytes,
                width = upright.width,
                height = upright.height,
                targetSize = RgbaFrameUtils.MIRAGE_INPUT_SIZE
            )

            val query = currentQuery
            val resultJson = NativeBridge.analyzeFrame(
                rgbaBytes = resized.bytes,
                width = resized.width,
                height = resized.height,
                query = query
            )
            val summary = RgbaFrameUtils.summarizeMirageJson(resultJson)
            _state.value = _state.value.copy(
                isAnalyzing = false,
                lastQuery = query,
                lastSummary = summary,
                lastResultJson = resultJson,
                lastError = null
            )
            pendingOneShot.getAndSet(null)?.complete(resultJson)
        } catch (t: Throwable) {
            val msg = t.message ?: "Frame analysis failed."
            _state.value = _state.value.copy(isAnalyzing = false, lastError = msg)
            pendingOneShot.getAndSet(null)?.complete(
                """{"ok":false,"error_code":"VISION_EXCEPTION","message":"${msg.replace("\"", "'")}"}"""
            )
        } finally {
            image.close()
        }
    }

    fun shutdown() {
        analysisExecutor.shutdown()
    }

    companion object {
        const val DEFAULT_QUERY = "Describe objects and visible text."
    }
}
