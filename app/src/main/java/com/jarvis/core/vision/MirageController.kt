package com.jarvis.core.vision

import android.content.Context
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.jarvis.core.native.NativeBridge
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.Executors

data class CameraSessionState(
    val isActive: Boolean = false,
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
 * Always releases the CameraX ISP session (400-700 MB RAM) before FallbackLlmManager loads.
 */
class MirageController(
    private val context: Context
) : CameraSessionController {
    private val mutex = Mutex()
    private val analysisExecutor = Executors.newSingleThreadExecutor()

    @Volatile
    private var cameraProvider: ProcessCameraProvider? = null

    @Volatile
    private var active: Boolean = false

    @Volatile
    private var currentQuery: String = "Describe objects and visible text."

    private val _state = MutableStateFlow(CameraSessionState())
    val state: StateFlow<CameraSessionState> = _state.asStateFlow()

    override fun isCameraActive(): Boolean = active

    fun startSession(lifecycleOwner: LifecycleOwner, query: String = currentQuery) {
        currentQuery = query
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
                _state.value = CameraSessionState(isActive = true)
            } catch (t: Throwable) {
                active = false
                _state.value = CameraSessionState(
                    isActive = false,
                    lastError = t.message ?: "CameraX bind failed."
                )
            }
        }, ContextCompat.getMainExecutor(context))
    }

    /**
     * Sequential Camera Handoff gate: unbinds CameraX synchronously under a mutex
     * so Camera ISP RAM never overlaps with FallbackLlmManager.
     */
    override suspend fun closeCameraSession() = mutex.withLock {
        val provider = cameraProvider
        if (provider != null) {
            ContextCompat.getMainExecutor(context).execute {
                try {
                    provider.unbindAll()
                } catch (_: Throwable) {
                    // Safe teardown.
                }
            }
        }
        active = false
        _state.value = _state.value.copy(isActive = false)
    }

    private fun analyzeProxy(image: ImageProxy) {
        try {
            if (!NativeBridge.isLibraryLoaded()) {
                _state.value = _state.value.copy(
                    lastError = "libjarvis_jni.so is not loaded."
                )
                return
            }
            val buffer = image.planes[0].buffer
            val bytes = ByteArray(buffer.remaining())
            buffer.get(bytes)

            val resultJson = NativeBridge.analyzeFrame(
                rgbaBytes = bytes,
                width = image.width,
                height = image.height,
                query = currentQuery
            )
            _state.value = _state.value.copy(lastResultJson = resultJson, lastError = null)
        } catch (t: Throwable) {
            _state.value = _state.value.copy(lastError = t.message ?: "Frame analysis failed.")
        } finally {
            image.close()
        }
    }

    fun shutdown() {
        analysisExecutor.shutdown()
    }
}
