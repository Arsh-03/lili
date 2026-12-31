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

        // Strip polite/wake/ordinal prefixes, trailing "please", and standalone "the".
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

            "go home", "home", "home screen", "home page", "close app", "close this app" ->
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

            "lock phone", "lock screen", "lock my phone", "lock device", "screen lock",
            "phone lock", "phone lock kar", "phone lock karo", "screen band kar" ->
                return ToolCall(ToolRegistry.GLOBAL_ACTION, """{"action":"lock_screen"}""")

            "open shorts", "go to shorts", "go to shorts page", "take me to shorts", "shorts" ->
                return ToolCall(ToolRegistry.CLICK_LABEL, """{"label":"Shorts"}""")

            "open reels", "go to reels", "go to reels page", "take me to reels", "reels" ->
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

        // Draft message reflex (NEVER auto-sends):
        // - "message my friend Mars Koli, 'Hi'" -> contact="mars koli", message="hi"
        // - "message Rahul hi there" -> contact="rahul", message="hi there"
        // - "message a person named Craze" -> contact="craze", message="" (opens/searches chat)
        parseDraftMessage(cmd)?.let { return it }

        // Safe in-app navigation tab clicks: "go to subscriptions page", "click on home page", "tap search"
        GO_TO_LABEL_REGEX.matchEntire(cmd)?.let { match ->
            val rawLabel = match.groupValues[1].trim()
                .replace(TRAILING_UI_NOUN_REGEX, "")
                .trim()
            val words = rawLabel.split(" ").filter { it.isNotEmpty() }
            if (rawLabel.isNotEmpty() && words.size <= 3 && words.none { it in LAUNCH_STOP_WORDS }) {
                return ToolCall(
                    ToolRegistry.CLICK_LABEL,
                    MiniJson.stringify(mapOf("label" to rawLabel))
                )
            }
        }

        // Generic single-app launch reflex ("open whatsapp", "open play store", "open and tick gravity")
        val launchMatch = LAUNCH_APP_REGEX.matchEntire(cmd)
        if (launchMatch != null) {
            val rawTarget = launchMatch.groupValues[1].trim()
                .trim('"', '\'', '.', ',', '!', '?')
                .removePrefix("my ")
                .removeSuffix(" app")
                .trim()
            val words = rawTarget.split(" ").filter { it.isNotEmpty() }
            val hasMultiStepVerbAfterAnd = MULTI_STEP_AND_VERB_REGEX.containsMatchIn(rawTarget)
            val hasCompoundOrUiStop = words.isEmpty() ||
                words.size > 4 ||
                hasMultiStepVerbAfterAnd ||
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

    private fun parseDraftMessage(cmd: String): ToolCall? {
        val verbMatch = DRAFT_VERB_PREFIX_REGEX.matchEntire(cmd) ?: return null
        val rawRest = verbMatch.groupValues[1].trim()
        val hasExplicitContactFiller = EXPLICIT_CONTACT_ONLY_REGEX.containsMatchIn(rawRest)
        val rest = rawRest
            .replace(CONTACT_FILLER_REGEX, "")
            .trim()
        if (rest.isEmpty()) return null

        // 1. Explicit delimiter between contact and message: comma, colon, quote, or "saying"
        val delimMatch = MESSAGE_DELIMITER_REGEX.matchEntire(rest)
        if (delimMatch != null) {
            val contact = delimMatch.groupValues[1].trim().trim('"', '\'', ',')
            val message = delimMatch.groupValues[2].trim().trim('"', '\'', ' ')
            if (contact.isNotEmpty() && contact.split(" ").size <= 3 && !ConfidenceRouter.isRiskyLabel(contact)) {
                return ToolCall(
                    ToolRegistry.DRAFT_MESSAGE,
                    MiniJson.stringify(mapOf("contact" to contact, "message" to message))
                )
            }
        }

        val words = rest.split(" ").filter { it.isNotEmpty() }
        // 2. Single-word contact-only ("message Craze" -> open/search chat)
        if (words.size == 1) {
            val contact = words[0].trim('"', '\'', ',')
            if (contact.isNotEmpty() && !ConfidenceRouter.isRiskyLabel(contact)) {
                return ToolCall(
                    ToolRegistry.DRAFT_MESSAGE,
                    MiniJson.stringify(mapOf("contact" to contact, "message" to ""))
                )
            }
            return null
        }

        // 3. Two words without delimiter:
        //    - If explicit filler was used ("message a person named Mars Koli"), treat as 2-word contact.
        //    - Otherwise if the 2nd word looks like a message/greeting ("message mumma hi"), split!
        if (words.size == 2) {
            val first = words[0].trim('"', '\'', ',')
            val second = words[1].trim('"', '\'', ',', ':')
            if (hasExplicitContactFiller || second !in SHORT_MESSAGE_STARTERS) {
                val contact = "$first $second".trim()
                if (contact.isNotEmpty() && !ConfidenceRouter.isRiskyLabel(contact)) {
                    return ToolCall(
                        ToolRegistry.DRAFT_MESSAGE,
                        MiniJson.stringify(mapOf("contact" to contact, "message" to ""))
                    )
                }
            } else if (first.isNotEmpty() && !ConfidenceRouter.isRiskyLabel(first)) {
                return ToolCall(
                    ToolRegistry.DRAFT_MESSAGE,
                    MiniJson.stringify(mapOf("contact" to first, "message" to second))
                )
            }
            return null
        }

        // 4. Multi-word without delimiter ("message rahul hi there") -> 1-word contact + message.
        val contact = words[0].trim('"', '\'', ',')
        val message = words.drop(1).joinToString(" ").trim('"', '\'', ',', ':')
        if (contact.isNotEmpty() && message.isNotEmpty() && !ConfidenceRouter.isRiskyLabel(contact)) {
            return ToolCall(
                ToolRegistry.DRAFT_MESSAGE,
                MiniJson.stringify(mapOf("contact" to contact, "message" to message))
            )
        }
        return null
    }

    private val MULTI_SPACE = Regex("\\s+")
    private val DND_PHRASE_REGEX = Regex("\\bdo not disturb\\b")
    private val NEGATION_REGEX = Regex("\\b(don't|dont|do not|never|not)\\b")
    private val POLITE_PREFIX_REGEX =
        Regex("^(?:(?:hey|hi|ok|okay)\\s+)?(?:lili\\s+)?(?:(?:first|second|third|finally|please|can you|could you|would you)\\s+[,:]?\\s*)*")
    private val TRAILING_PLEASE_REGEX = Regex("\\s+please$")
    private val ARTICLE_THE_REGEX = Regex("\\bthe\\b")
    private val CLOSE_APP_REGEX = Regex("^close\\s+[a-z0-9 ]{2,25}$")
    private val DRAFT_VERB_PREFIX_REGEX = Regex(
        "^(?:(?:send\\s+(?:a\\s+)?message\\s+to|message|whatsapp|text|dm)\\s+|open\\s+(?:a\\s+)?group\\s+chat\\s+(?:(?:named|called|with)\\s+)?|open\\s+(?:a\\s+)?chat\\s+(?:(?:named|called|with)\\s+)?|open\\s+group\\s+(?:named|called)\\s+)(.+)$"
    )
    private val EXPLICIT_CONTACT_ONLY_REGEX = Regex(
        "^(?:to\\s+)?(?:a\\s+person\\s+named|person\\s+named|someone\\s+named|a\\s+guy\\s+named|guy\\s+named|contact\\s+named|friend\\s+named|a\\s+group\\s+named|group\\s+named|named)\\s+"
    )
    private val CONTACT_FILLER_REGEX = Regex(
        "^(?:to\\s+)?(?:(?:my\\s+friend|my\\s+brother|my\\s+sister|my\\s+contact|a\\s+person\\s+named|person\\s+named|someone\\s+named|a\\s+guy\\s+named|guy\\s+named|contact\\s+named|friend\\s+named|a\\s+group\\s+named|group\\s+named|named|called)\\s+)+"
    )
    private val SHORT_MESSAGE_STARTERS = setOf(
        "hi", "hii", "hiii", "hey", "heyy", "hello", "helo", "yo", "sup",
        "ok", "okay", "k", "kk", "yes", "yeah", "yep", "no", "nope", "sure",
        "thanks", "thank", "ty", "thx", "sorry", "bye", "gn", "gm", "goodnight",
        "haan", "ha", "han", "nahi", "na", "ji", "kya", "acha", "achha", "thik",
        "theek", "chal", "chalo", "sun", "suno", "bata", "kahan", "kab", "kaise",
        "call", "come", "wait", "done", "soon", "here", "home", "busy", "free",
        "help", "ping", "please", "pls", "plz", "love", "miss", "test", "testing",
        "namaste", "hola", "hru", "wyd", "brb", "omw"
    )
    private val MESSAGE_DELIMITER_REGEX = Regex(
        """^([a-z0-9][a-z0-9 ._-]{0,30}?)(?:\s*[,:]\s*|\s+saying\s+|\s+['"])(.+)$"""
    )
    private val TRAILING_UI_NOUN_REGEX = Regex("\\s+(?:page|tab|button|section|screen|icon|option)$")
    private val GO_TO_LABEL_REGEX = Regex("^(?:go\\s+to|take\\s+me\\s+to|switch\\s+to|click\\s+on|tap)\\s+(.+)$")
    private val LAUNCH_APP_REGEX = Regex("^(?:open|launch|start)\\s+(.+)$")
    private val APP_NAME_REGEX = Regex("^[a-z0-9][a-z0-9 +&.]{0,30}$")
    private val MULTI_STEP_AND_VERB_REGEX = Regex(
        "\\band\\s+(?:then|open|launch|start|close|exit|quit|go|take|switch|tap|click|press|message|text|whatsapp|dm|send|scroll|swipe|prev|previous|turn|enable|disable|search|find|type|draft|capture|snap|inspect|look|back|home|lock)\\b"
    )
    private val LAUNCH_STOP_WORDS = setOf("then", "with", "for", "in", "to", "on", "from", "of")
    private val LAUNCH_EXCLUDED_TARGETS = setOf(
        "it", "this", "that", "up", "down", "menu", "link", "tab", "page",
        "window", "drawer", "notifications", "keyboard"
    )
}
