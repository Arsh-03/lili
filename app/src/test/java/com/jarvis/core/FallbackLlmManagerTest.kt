package com.jarvis.core

import com.jarvis.core.agent.FallbackConfig
import com.jarvis.core.agent.FallbackLlmManager
import com.jarvis.core.agent.FallbackRuntime
import com.jarvis.core.vision.CameraSessionController
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FallbackLlmManagerTest {
    @Test
    fun closesCameraBeforeLoadingAndEnforcesSafeFlags() = runBlocking {
        val events = mutableListOf<String>()
        var capturedConfig: FallbackConfig? = null

        val fakeCamera = object : CameraSessionController {
            private var active = true
            override suspend fun closeCameraSession() {
                active = false
                events.add("camera_closed")
            }
            override fun isCameraActive(): Boolean = active
        }

        val fakeRuntime = object : FallbackRuntime {
            override fun load(config: FallbackConfig): Boolean {
                capturedConfig = config
                events.add("model_loaded")
                return true
            }
            override fun generate(prompt: String, maxTokens: Int): String {
                events.add("generated")
                return """{"ok":true,"text":"done"}"""
            }
            override fun unload(): Boolean {
                events.add("unloaded")
                return true
            }
        }

        val manager = FallbackLlmManager(
            cameraController = fakeCamera,
            hasMemoryHeadroom = { true },
            runtime = fakeRuntime,
            config = FallbackConfig(
                maxContext = 4096, // must be clamped to 2048
                useMmap = false,   // must be forced true
                useMlock = true,   // must be forced false
                idleUnloadMs = 10_000L
            )
        )

        manager.generate("hello")

        assertEquals(listOf("camera_closed", "model_loaded", "generated"), events)
        assertFalse(fakeCamera.isCameraActive())
        assertEquals(2048, capturedConfig!!.maxContext)
        assertTrue(capturedConfig!!.useMmap)
        assertFalse(capturedConfig!!.useMlock)
        manager.unloadNow()
    }

    @Test
    fun blocksLoadWhenLowMemoryHeadroom() = runBlocking {
        var loaded = false
        val fakeCamera = object : CameraSessionController {
            override suspend fun closeCameraSession() {}
            override fun isCameraActive(): Boolean = false
        }
        val fakeRuntime = object : FallbackRuntime {
            override fun load(config: FallbackConfig): Boolean {
                loaded = true
                return true
            }
            override fun generate(prompt: String, maxTokens: Int): String = ""
            override fun unload(): Boolean = true
        }

        val manager = FallbackLlmManager(
            cameraController = fakeCamera,
            hasMemoryHeadroom = { false },
            runtime = fakeRuntime
        )

        val out = manager.generate("test")
        assertFalse(loaded)
        assertTrue(out.contains("LOW_MEMORY_HEADROOM"))
    }
}
