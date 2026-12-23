package com.jarvis.core.agent

data class ToolExecutionResult(
    val ok: Boolean,
    val tool: String,
    val detail: String
)

/**
 * Pure-Kotlin handler interface so [ToolExecutor] can be unit-tested on the JVM
 * without Android AccessibilityService, PackageManager, or CameraManager dependencies.
 */
interface ToolActionHandler {
    fun launchApp(packageName: String): ToolExecutionResult
    fun clickNode(id: Int): ToolExecutionResult
    fun clickXy(x: Float, y: Float): ToolExecutionResult
    fun inputText(id: Int, text: String): ToolExecutionResult
    fun scrollScreen(direction: String): ToolExecutionResult
    fun inspectCamera(query: String): ToolExecutionResult
    fun capturePhoto(): ToolExecutionResult =
        ToolExecutionResult(false, ToolRegistry.CAPTURE_PHOTO, "Camera shutter is not supported.")
    fun toggleSystem(setting: String, state: String): ToolExecutionResult
}

/**
 * Validates and dispatches typed Needle 3 [ToolCall] objects to a [ToolActionHandler].
 */
class ToolExecutor(
    private val handler: ToolActionHandler
) {
    fun execute(call: ToolCall): ToolExecutionResult {
        val args = MiniJson.parseObject(call.argsJson)
            ?: return ToolExecutionResult(false, call.name, "Invalid tool arguments JSON: ${call.argsJson}")

        return when (call.name) {
            ToolRegistry.LAUNCH_APP -> {
                val pkg = args.readString("package_name")
                if (pkg.isNullOrBlank()) {
                    ToolExecutionResult(false, call.name, "Missing 'package_name'.")
                } else {
                    handler.launchApp(pkg.trim())
                }
            }

            ToolRegistry.CLICK_NODE -> {
                val id = args.readInt("id")
                if (id == null || id <= 0) {
                    ToolExecutionResult(false, call.name, "Invalid or missing node 'id'.")
                } else {
                    handler.clickNode(id)
                }
            }

            ToolRegistry.CLICK_XY -> {
                val x = args.readFloat("x")
                val y = args.readFloat("y")
                if (x == null || y == null || x < 0f || y < 0f) {
                    ToolExecutionResult(false, call.name, "Invalid or missing 'x'/'y' coordinates.")
                } else {
                    handler.clickXy(x, y)
                }
            }

            ToolRegistry.INPUT_TEXT -> {
                val id = args.readInt("id")
                val text = args.readString("text")
                if (id == null || id <= 0 || text == null) {
                    ToolExecutionResult(false, call.name, "Invalid 'id' or missing 'text'.")
                } else {
                    handler.inputText(id, text)
                }
            }

            ToolRegistry.SCROLL_SCREEN -> {
                val direction = args.readString("direction")?.trim()?.lowercase()
                if (direction !in VALID_DIRECTIONS) {
                    ToolExecutionResult(false, call.name, "Invalid scroll direction '$direction'.")
                } else {
                    handler.scrollScreen(direction!!)
                }
            }

            ToolRegistry.INSPECT_CAMERA -> {
                val query = args.readString("query")?.trim().orEmpty()
                    .ifEmpty { "Describe objects and visible text." }
                handler.inspectCamera(query)
            }

            ToolRegistry.CAPTURE_PHOTO -> handler.capturePhoto()

            ToolRegistry.TOGGLE_SYSTEM -> {
                val setting = args.readString("setting")?.trim()?.lowercase()
                val state = args.readString("state")?.trim()?.lowercase()
                if (setting !in VALID_SETTINGS || state !in VALID_STATES) {
                    ToolExecutionResult(
                        false,
                        call.name,
                        "Invalid setting ('$setting') or state ('$state')."
                    )
                } else {
                    handler.toggleSystem(setting!!, state!!)
                }
            }

            else -> ToolExecutionResult(false, call.name, "Unknown tool '${call.name}'.")
        }
    }

    private fun Map<String, Any?>.readString(key: String): String? = this[key] as? String

    private fun Map<String, Any?>.readInt(key: String): Int? = when (val v = this[key]) {
        is Number -> v.toInt()
        is String -> v.toIntOrNull()
        else -> null
    }

    private fun Map<String, Any?>.readFloat(key: String): Float? = when (val v = this[key]) {
        is Number -> v.toFloat()
        is String -> v.toFloatOrNull()
        else -> null
    }

    companion object {
        private val VALID_DIRECTIONS = setOf("up", "down", "left", "right")
        private val VALID_SETTINGS = setOf("wifi", "bluetooth", "flashlight", "dnd")
        private val VALID_STATES = setOf("on", "off")
    }
}
