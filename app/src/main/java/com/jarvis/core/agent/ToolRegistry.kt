package com.jarvis.core.agent

/**
 * Cactus 4 / Needle 3 JSON Schema tool definitions.
 * Follows the official Needle 3 tool-design contract:
 * - Proper JSON Schema `parameters` (`type`, `properties`, `enum`, `required`)
 * - Plain action descriptions with everyday synonyms (e.g. torch -> flashlight)
 * - Regex `triggers` for reliable routing on common command phrasings
 */
object ToolRegistry {
    const val LAUNCH_APP = "launch_app"
    const val CLICK_NODE = "click_node"
    const val CLICK_XY = "click_xy"
    const val INPUT_TEXT = "input_text"
    const val SCROLL_SCREEN = "scroll_screen"
    const val INSPECT_CAMERA = "inspect_camera"
    const val CAPTURE_PHOTO = "capture_photo"
    const val GLOBAL_ACTION = "global_action"
    const val CLICK_LABEL = "click_label"
    const val DRAFT_MESSAGE = "draft_message"
    const val TOGGLE_SYSTEM = "toggle_system"

    private val COMPACT_SCHEMA_JSON = """
[
  {
    "name": "launch_app",
    "description": "Open or launch an installed phone app such as WhatsApp, settings, or camera.",
    "triggers": ["\\b(open|launch|start)\\b"],
    "parameters": {
      "type": "object",
      "properties": {
        "package_name": {
          "type": "string",
          "description": "app name or Android package name to open"
        }
      },
      "required": ["package_name"]
    }
  },
  {
    "name": "click_node",
    "description": "Click or tap a UI element on the current screen by its numeric node id.",
    "parameters": {
      "type": "object",
      "properties": {
        "id": {
          "type": "integer",
          "minimum": 1,
          "description": "numeric node id from screen_nodes"
        }
      },
      "required": ["id"]
    }
  },
  {
    "name": "click_xy",
    "description": "Tap exact x and y pixel coordinates on the screen.",
    "parameters": {
      "type": "object",
      "properties": {
        "x": {
          "type": "integer",
          "minimum": 0,
          "description": "horizontal pixel coordinate"
        },
        "y": {
          "type": "integer",
          "minimum": 0,
          "description": "vertical pixel coordinate"
        }
      },
      "required": ["x", "y"]
    }
  },
  {
    "name": "input_text",
    "description": "Type text into an editable field identified by its numeric node id.",
    "parameters": {
      "type": "object",
      "properties": {
        "id": {
          "type": "integer",
          "minimum": 1,
          "description": "numeric node id of the text field"
        },
        "text": {
          "type": "string",
          "description": "exact text to enter"
        }
      },
      "required": ["id", "text"]
    }
  },
  {
    "name": "scroll_screen",
    "description": "Scroll or swipe the screen up, down, left, or right.",
    "triggers": ["\\b(scroll|swipe)\\b.*\\b(up|down|left|right)\\b"],
    "parameters": {
      "type": "object",
      "properties": {
        "direction": {
          "type": "string",
          "enum": ["up", "down", "left", "right"],
          "description": "direction to scroll"
        }
      },
      "required": ["direction"]
    }
  },
  {
    "name": "inspect_camera",
    "description": "Look through the phone camera and describe visible objects or text.",
    "triggers": ["\\b(inspect|describe)\\s+camera\\b", "\\bwhat is in front\\b", "\\bidentify this\\b"],
    "parameters": {
      "type": "object",
      "properties": {
        "query": {
          "type": "string",
          "description": "what to look for or read in the camera view"
        }
      }
    }
  },
  {
    "name": "capture_photo",
    "description": "Press the camera shutter button to take or click a photo.",
    "triggers": ["\\b(take|click|capture|snap)\\s+(a\\s+)?(photo|picture|selfie)\\b"],
    "parameters": {
      "type": "object",
      "properties": {}
    }
  },
  {
    "name": "global_action",
    "description": "Perform Android global navigation: home, back, recents, app_drawer, notifications, quick_settings, or lock_screen.",
    "triggers": ["\\b(go\\s+home|go\\s+back|recents|switch\\s+app|app\\s+drawer|notifications|quick\\s+settings|lock\\s+screen|lock\\s+phone)\\b"],
    "parameters": {
      "type": "object",
      "properties": {
        "action": {
          "type": "string",
          "enum": ["home", "back", "recents", "app_drawer", "notifications", "quick_settings", "lock_screen"],
          "description": "global Android action to perform"
        }
      },
      "required": ["action"]
    }
  },
  {
    "name": "click_label",
    "description": "Tap a visible button or tab on the current screen by its text label (for example Shorts or Search).",
    "parameters": {
      "type": "object",
      "properties": {
        "label": {
          "type": "string",
          "description": "visible button or tab label to tap"
        }
      },
      "required": ["label"]
    }
  },
  {
    "name": "draft_message",
    "description": "Open a chat in WhatsApp for a contact and type a message draft without sending it.",
    "parameters": {
      "type": "object",
      "properties": {
        "contact": {
          "type": "string",
          "description": "contact name to search for"
        },
        "message": {
          "type": "string",
          "description": "message text to type as a draft"
        }
      },
      "required": ["contact", "message"]
    }
  },
  {
    "name": "toggle_system",
    "description": "Turn wifi, bluetooth, flashlight (torch), or do not disturb (dnd) on or off.",
    "triggers": ["\\b(flashlight|torch|wifi|wi-fi|bluetooth|dnd)\\b.*\\b(on|off)\\b", "\\b(turn|switch)\\s+(on|off)\\b.*\\b(flashlight|torch|wifi|bluetooth|dnd)\\b"],
    "parameters": {
      "type": "object",
      "properties": {
        "setting": {
          "type": "string",
          "enum": ["wifi", "bluetooth", "flashlight", "dnd"],
          "description": "setting name (torch means flashlight)"
        },
        "state": {
          "type": "string",
          "enum": ["on", "off"],
          "description": "on or off"
        }
      },
      "required": ["setting", "state"]
    }
  }
]
""".trimIndent()

    fun toCompactJson(): String = COMPACT_SCHEMA_JSON
}
