package com.jarvis.core

import com.jarvis.core.agent.ToolActionHandler
import com.jarvis.core.agent.ToolCall
import com.jarvis.core.agent.ToolExecutionResult
import com.jarvis.core.agent.ToolExecutor
import com.jarvis.core.agent.ToolRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolExecutorTest {
    private class RecordingHandler : ToolActionHandler {
        val calls = mutableListOf<String>()

        override fun launchApp(packageName: String): ToolExecutionResult {
            calls.add("launch_app:$packageName")
            return ToolExecutionResult(true, ToolRegistry.LAUNCH_APP, "launched $packageName")
        }

        override fun clickNode(id: Int): ToolExecutionResult {
            calls.add("click_node:$id")
            return ToolExecutionResult(true, ToolRegistry.CLICK_NODE, "clicked $id")
        }

        override fun clickXy(x: Float, y: Float): ToolExecutionResult {
            calls.add("click_xy:$x,$y")
            return ToolExecutionResult(true, ToolRegistry.CLICK_XY, "tapped")
        }

        override fun inputText(id: Int, text: String): ToolExecutionResult {
            calls.add("input_text:$id=$text")
            return ToolExecutionResult(true, ToolRegistry.INPUT_TEXT, "typed")
        }

        override fun scrollScreen(direction: String): ToolExecutionResult {
            calls.add("scroll_screen:$direction")
            return ToolExecutionResult(true, ToolRegistry.SCROLL_SCREEN, "scrolled")
        }

        override fun inspectCamera(query: String): ToolExecutionResult {
            calls.add("inspect_camera:$query")
            return ToolExecutionResult(true, ToolRegistry.INSPECT_CAMERA, "inspected")
        }

        override fun capturePhoto(): ToolExecutionResult {
            calls.add("capture_photo")
            return ToolExecutionResult(true, ToolRegistry.CAPTURE_PHOTO, "captured")
        }

        override fun toggleSystem(setting: String, state: String): ToolExecutionResult {
            calls.add("toggle_system:$setting=$state")
            return ToolExecutionResult(true, ToolRegistry.TOGGLE_SYSTEM, "toggled")
        }
    }

    @Test
    fun dispatchesAllValidTools() {
        val handler = RecordingHandler()
        val executor = ToolExecutor(handler)

        assertTrue(executor.execute(ToolCall(ToolRegistry.LAUNCH_APP, """{"package_name":"com.android.settings"}""")).ok)
        assertTrue(executor.execute(ToolCall(ToolRegistry.CLICK_NODE, """{"id":4}""")).ok)
        assertTrue(executor.execute(ToolCall(ToolRegistry.CLICK_XY, """{"x":100,"y":250.5}""")).ok)
        assertTrue(executor.execute(ToolCall(ToolRegistry.INPUT_TEXT, """{"id":2,"text":"hello"}""")).ok)
        assertTrue(executor.execute(ToolCall(ToolRegistry.SCROLL_SCREEN, """{"direction":"UP"}""")).ok)
        assertTrue(executor.execute(ToolCall(ToolRegistry.INSPECT_CAMERA, """{"query":"what is this"}""")).ok)
        assertTrue(executor.execute(ToolCall(ToolRegistry.CAPTURE_PHOTO, "{}")).ok)
        assertTrue(executor.execute(ToolCall(ToolRegistry.TOGGLE_SYSTEM, """{"setting":"flashlight","state":"on"}""")).ok)

        assertEquals(
            listOf(
                "launch_app:com.android.settings",
                "click_node:4",
                "click_xy:100.0,250.5",
                "input_text:2=hello",
                "scroll_screen:up",
                "inspect_camera:what is this",
                "capture_photo",
                "toggle_system:flashlight=on"
            ),
            handler.calls
        )
    }

    @Test
    fun rejectsInvalidArgsAndUnknownTools() {
        val handler = RecordingHandler()
        val executor = ToolExecutor(handler)

        assertFalse(executor.execute(ToolCall(ToolRegistry.CLICK_NODE, """{"id":0}""")).ok)
        assertFalse(executor.execute(ToolCall(ToolRegistry.SCROLL_SCREEN, """{"direction":"diagonal"}""")).ok)
        assertFalse(executor.execute(ToolCall(ToolRegistry.TOGGLE_SYSTEM, """{"setting":"airplane","state":"on"}""")).ok)
        assertFalse(executor.execute(ToolCall("format_phone", """{}""")).ok)
        assertFalse(executor.execute(ToolCall(ToolRegistry.LAUNCH_APP, "not-json")).ok)
        assertTrue(handler.calls.isEmpty())
    }
}
