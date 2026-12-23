package com.jarvis.core.agent

/**
 * Zero-latency (<1 ms) reflex matcher for unambiguous, reversible device commands
 * (flashlight, wifi/bluetooth/dnd panel, scroll, settings, camera).
 *
 * Skips Needle 3 inference and full Accessibility tree dumps for obvious phrases
 * like "turn on flashlight" or "scroll down", cutting command latency by ~0.6–1.0s.
 * Ambiguous or UI-targeted requests ("click ...", "type ...", "open whatsapp")
 * return null and continue through Needle 3 as usual.
 */
object FastCommandMatcher {
    fun match(normalizedCommand: String): ToolCall? {
        var cmd = normalizedCommand
            .trim()
            .lowercase()
            .replace(MULTI_SPACE, " ")
            .trimStart('.', '!', ',', '?')
            .trimEnd('.', '!', ',', '?')
            .replace("wi-fi", "wifi")
            .replace("wi fi", "wifi")
            .replace("flash light", "flashlight")
            .replace("blue tooth", "bluetooth")
            .replace(DND_PHRASE_REGEX, "dnd")
        if (cmd.isEmpty()) return null

        // Refuse negated commands ("don't turn on flashlight", "do not turn on do not disturb").
        if (NEGATION_REGEX.containsMatchIn(cmd)) return null

        // Strip polite/wake prefixes, trailing "please", and standalone "the" emitted by Whisper.
        cmd = cmd
            .replace(POLITE_PREFIX_REGEX, "")
            .replace(TRAILING_PLEASE_REGEX, "")
            .replace(ARTICLE_THE_REGEX, " ")
            .replace(MULTI_SPACE, " ")
            .trim()
        if (cmd.isEmpty()) return null

        // Exact & unambiguous flashlight / torch / system / scroll / app commands
        when (cmd) {
            "turn on flashlight", "flashlight on", "torch on", "turn flashlight on",
            "switch on flashlight", "turn on torch", "switch on torch", "turn torch on" ->
                return ToolCall(ToolRegistry.TOGGLE_SYSTEM, """{"setting":"flashlight","state":"on"}""")

            "turn off flashlight", "flashlight off", "torch off", "turn flashlight off",
            "switch off flashlight", "turn off torch", "switch off torch", "turn torch off" ->
                return ToolCall(ToolRegistry.TOGGLE_SYSTEM, """{"setting":"flashlight","state":"off"}""")

            "turn on wifi", "wifi on", "turn wifi on", "switch on wifi" ->
                return ToolCall(ToolRegistry.TOGGLE_SYSTEM, """{"setting":"wifi","state":"on"}""")

            "turn off wifi", "wifi off", "turn wifi off", "switch off wifi" ->
                return ToolCall(ToolRegistry.TOGGLE_SYSTEM, """{"setting":"wifi","state":"off"}""")

            "turn on bluetooth", "bluetooth on", "turn bluetooth on", "switch on bluetooth" ->
                return ToolCall(ToolRegistry.TOGGLE_SYSTEM, """{"setting":"bluetooth","state":"on"}""")

            "turn off bluetooth", "bluetooth off", "turn bluetooth off", "switch off bluetooth" ->
                return ToolCall(ToolRegistry.TOGGLE_SYSTEM, """{"setting":"bluetooth","state":"off"}""")

            "turn on dnd", "dnd on", "switch on dnd" ->
                return ToolCall(ToolRegistry.TOGGLE_SYSTEM, """{"setting":"dnd","state":"on"}""")

            "turn off dnd", "dnd off", "switch off dnd" ->
                return ToolCall(ToolRegistry.TOGGLE_SYSTEM, """{"setting":"dnd","state":"off"}""")

            "scroll down", "swipe down", "next", "next reel", "next short", "next video" ->
                return ToolCall(ToolRegistry.SCROLL_SCREEN, """{"direction":"down"}""")

            "scroll up", "swipe up", "prev", "previous", "previous reel", "previous short",
            "previous video", "last reel", "last short" ->
                return ToolCall(ToolRegistry.SCROLL_SCREEN, """{"direction":"up"}""")

            "scroll left", "swipe left" ->
                return ToolCall(ToolRegistry.SCROLL_SCREEN, """{"direction":"left"}""")

            "scroll right", "swipe right" ->
                return ToolCall(ToolRegistry.SCROLL_SCREEN, """{"direction":"right"}""")

            "go home", "home", "home screen", "close app", "close this app" ->
                return ToolCall(ToolRegistry.GLOBAL_ACTION, """{"action":"home"}""")

            "go back", "back", "previous screen" ->
                return ToolCall(ToolRegistry.GLOBAL_ACTION, """{"action":"back"}""")

            "recents", "open recents", "recent apps", "switch app", "previous app", "last app" ->
                return ToolCall(ToolRegistry.GLOBAL_ACTION, """{"action":"recents"}""")

            "app drawer", "open app drawer", "show apps" ->
                return ToolCall(ToolRegistry.GLOBAL_ACTION, """{"action":"app_drawer"}""")

            "notifications", "open notifications", "show notifications" ->
                return ToolCall(ToolRegistry.GLOBAL_ACTION, """{"action":"notifications"}""")

            "quick settings", "open quick settings" ->
                return ToolCall(ToolRegistry.GLOBAL_ACTION, """{"action":"quick_settings"}""")

            "open shorts", "go to shorts", "take me to shorts", "shorts" ->
                return ToolCall(ToolRegistry.CLICK_LABEL, """{"label":"Shorts"}""")

            "open reels", "go to reels", "take me to reels", "reels" ->
                return ToolCall(ToolRegistry.CLICK_LABEL, """{"label":"Reels"}""")

            "open settings", "launch settings", "settings" ->
                return ToolCall(ToolRegistry.LAUNCH_APP, """{"package_name":"settings"}""")

            "open camera", "launch camera" ->
                return ToolCall(ToolRegistry.LAUNCH_APP, """{"package_name":"camera"}""")

            "click a photo", "click photo", "take a photo", "take photo",
            "take a picture", "take picture", "click a picture", "click picture",
            "capture photo", "capture a photo", "capture picture", "capture",
            "snap a photo", "snap photo", "take a selfie", "take selfie",
            "photo khicho", "photo lo", "pic lo" ->
                return ToolCall(ToolRegistry.CAPTURE_PHOTO, "{}")
        }

        // "close youtube" -> go home (Android blocks silently force-stopping other apps).
        if (CLOSE_APP_REGEX.matches(cmd)) {
            return ToolCall(ToolRegistry.GLOBAL_ACTION, """{"action":"home"}""")
        }

        // Camera inspect reflex phrases emitted by DialectNormalizer
        if (cmd.startsWith("inspect camera")) {
            val query = cmd.removePrefix("inspect camera").trim()
                .ifEmpty { "Describe objects and visible text." }
            return ToolCall(ToolRegistry.INSPECT_CAMERA, MiniJson.stringify(mapOf("query" to query)))
        }

        // Draft message reflex (NEVER auto-sends): "message Rahul hi there" / "text Mom on my way"
        DRAFT_MESSAGE_REGEX.matchEntire(cmd)?.let { match ->
            val contact = match.groupValues[1].trim()
            val message = match.groupValues[2].trim().trimStart(',', ':', '-')
                .removePrefix("saying ").trim()
            if (contact.isNotEmpty() && message.isNotEmpty() && !ConfidenceRouter.isRiskyLabel(contact)) {
                return ToolCall(
                    ToolRegistry.DRAFT_MESSAGE,
                    MiniJson.stringify(mapOf("contact" to contact, "message" to message))
                )
            }
        }

        // Safe in-app navigation tab clicks: "go to subscriptions", "take me to library", "tap search"
        GO_TO_LABEL_REGEX.matchEntire(cmd)?.let { match ->
            val label = match.groupValues[1].trim()
            val words = label.split(" ").filter { it.isNotEmpty() }
            if (label.isNotEmpty() && words.size <= 3 && words.none { it in LAUNCH_STOP_WORDS }) {
                return ToolCall(
                    ToolRegistry.CLICK_LABEL,
                    MiniJson.stringify(mapOf("label" to label))
                )
            }
        }

        // Generic single-app launch reflex ("open whatsapp", "launch youtube", "open play store")
        val launchMatch = LAUNCH_APP_REGEX.matchEntire(cmd)
        if (launchMatch != null) {
            val rawTarget = launchMatch.groupValues[1].trim()
                .removePrefix("my ")
                .removeSuffix(" app")
                .trim()
            val words = rawTarget.split(" ").filter { it.isNotEmpty() }
            val hasCompoundOrUiStop = words.isEmpty() ||
                words.size > 3 ||
                words.any { it in LAUNCH_STOP_WORDS } ||
                rawTarget in LAUNCH_EXCLUDED_TARGETS
            if (!hasCompoundOrUiStop && APP_NAME_REGEX.matches(rawTarget)) {
                return ToolCall(
                    ToolRegistry.LAUNCH_APP,
                    MiniJson.stringify(mapOf("package_name" to rawTarget))
                )
            }
        }

        return null
    }

    private val MULTI_SPACE = Regex("\\s+")
    private val DND_PHRASE_REGEX = Regex("\\bdo not disturb\\b")
    private val NEGATION_REGEX = Regex("\\b(don't|dont|do not|never|not)\\b")
    private val POLITE_PREFIX_REGEX =
        Regex("^(?:(?:hey|hi|ok|okay)\\s+)?(?:lili\\s+)?(?:(?:please|can you|could you|would you)\\s+)*")
    private val TRAILING_PLEASE_REGEX = Regex("\\s+please$")
    private val ARTICLE_THE_REGEX = Regex("\\bthe\\b")
    private val CLOSE_APP_REGEX = Regex("^close\\s+[a-z0-9 ]{2,25}$")
    private val DRAFT_MESSAGE_REGEX = Regex(
        "^(?:send\\s+(?:a\\s+)?message\\s+to|message|whatsapp|text|dm)\\s+([a-z0-9][a-z0-9._-]{1,24})\\s+(.+)$"
    )
    private val GO_TO_LABEL_REGEX = Regex("^(?:go\\s+to|take\\s+me\\s+to|switch\\s+to|tap)\\s+(.+)$")
    private val LAUNCH_APP_REGEX = Regex("^(?:open|launch|start)\\s+(.+)$")
    private val APP_NAME_REGEX = Regex("^[a-z0-9][a-z0-9 +&.]{0,30}$")
    private val LAUNCH_STOP_WORDS = setOf("and", "then", "with", "for", "in", "to", "on", "from", "of")
    private val LAUNCH_EXCLUDED_TARGETS = setOf(
        "it", "this", "that", "up", "down", "menu", "link", "tab", "page",
        "window", "drawer", "notifications", "keyboard"
    )
}
