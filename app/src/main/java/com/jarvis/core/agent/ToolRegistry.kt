package com.jarvis.core.agent

/**
 * Narrow JSON tool schemas exposed to Needle 3 (~29 MB router).
 * Kept compact to preserve Needle 3's 1,024-token context budget.
 */
object ToolRegistry {
    const val LAUNCH_APP = "launch_app"
    const val CLICK_NODE = "click_node"
    const val CLICK_XY = "click_xy"
    const val INPUT_TEXT = "input_text"
    const val SCROLL_SCREEN = "scroll_screen"
    const val INSPECT_CAMERA = "inspect_camera"
    const val TOGGLE_SYSTEM = "toggle_system"

    private val COMPACT_SCHEMA_JSON = """
[
  {"name":"launch_app","args":{"package_name":"string"}},
  {"name":"click_node","args":{"id":"int"}},
  {"name":"click_xy","args":{"x":"int","y":"int"}},
  {"name":"input_text","args":{"id":"int","text":"string"}},
  {"name":"scroll_screen","args":{"direction":"up|down|left|right"}},
  {"name":"inspect_camera","args":{"query":"string"}},
  {"name":"toggle_system","args":{"setting":"wifi|bluetooth|flashlight|dnd","state":"on|off"}}
]
""".trimIndent()

    fun toCompactJson(): String = COMPACT_SCHEMA_JSON
}
