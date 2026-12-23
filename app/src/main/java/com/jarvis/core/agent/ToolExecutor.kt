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
    fun globalAction(action: String): ToolExecutionResult =
        ToolExecutionResult(false, ToolRegistry.GLOBAL_ACTION, "Global action '$action' is not supported.")
    fun clickLabel(label: String): ToolExecutionResult =
        ToolExecutionResult(false, ToolRegistry.CLICK_LABEL, "Label click '$label' is not supported.")
    fun draftMessage(contact: String, message: String): ToolExecutionResult =
        ToolExecutionResult(false, ToolRegistry.DRAFT_MESSAGE, "Draft message is not supported.")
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

            ToolRegistry.GLOBAL_ACTION -> {
                val action = args.readString("action")?.trim()?.lowercase()
                if (action !in VALID_GLOBAL_ACTIONS) {
                    ToolExecutionResult(false, call.name, "Invalid global action '$action'.")
                } else {
                    handler.globalAction(action!!)
                }
            }

            ToolRegistry.CLICK_LABEL -> {
                val label = args.readString("label")?.trim()
                if (label.isNullOrBlank()) {
                    ToolExecutionResult(false, call.name, "Missing 'label'.")
                } else {
                    handler.clickLabel(label)
                }
            }

            ToolRegistry.DRAFT_MESSAGE -> {
                val contact = args.readString("contact")?.trim()
                val message = args.readString("message")?.trim()
                if (contact.isNullOrBlank() || message.isNullOrBlank()) {
                    ToolExecutionResult(false, call.name, "Missing 'contact' or 'message'.")
                } else {
                    handler.draftMessage(contact, message)
                }
            }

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
        private val VALID_GLOBAL_ACTIONS = setOf(
            "home", "back", "recents", "app_drawer", "notifications", "quick_settings"
        )
    }
}
