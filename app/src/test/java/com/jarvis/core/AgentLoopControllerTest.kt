package com.jarvis.core

import com.jarvis.core.agent.AgentLoopController
import com.jarvis.core.agent.ConfidenceRouter
import com.jarvis.core.agent.DialectNormalizer
import com.jarvis.core.agent.ToolActionHandler
import com.jarvis.core.agent.ToolExecutionResult
import com.jarvis.core.agent.ToolExecutor
import com.jarvis.core.agent.ToolRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentLoopControllerTest {
    private class FakeHandler : ToolActionHandler {
        val executed = mutableListOf<String>()

        override fun launchApp(packageName: String) = record(ToolRegistry.LAUNCH_APP, packageName)
        override fun clickNode(id: Int) = record(ToolRegistry.CLICK_NODE, "$id")
        override fun clickXy(x: Float, y: Float) = record(ToolRegistry.CLICK_XY, "$x,$y")
        override fun inputText(id: Int, text: String) = record(ToolRegistry.INPUT_TEXT, "$id:$text")
        override fun scrollScreen(direction: String) = record(ToolRegistry.SCROLL_SCREEN, direction)
        override fun inspectCamera(query: String) = record(ToolRegistry.INSPECT_CAMERA, query)
        override fun capturePhoto() = record(ToolRegistry.CAPTURE_PHOTO, "shutter")
        override fun globalAction(action: String) = record(ToolRegistry.GLOBAL_ACTION, action)
        override fun clickLabel(label: String) = record(ToolRegistry.CLICK_LABEL, label)
        override fun draftMessage(contact: String, message: String) =
            record(ToolRegistry.DRAFT_MESSAGE, "$contact:$message")
        override fun toggleSystem(setting: String, state: String) = record(ToolRegistry.TOGGLE_SYSTEM, "$setting=$state")

        private fun record(tool: String, arg: String): ToolExecutionResult {
            executed.add("$tool($arg)")
            return ToolExecutionResult(true, tool, "done $arg")
        }
    }

    @Test
    fun normalizesDialectAndReflexExecutesFlashlightWithoutModel() {
        val handler = FakeHandler()
        var modelCalled = false
        var screenQueried = false
        val controller = AgentLoopController(
            router = ConfidenceRouter(),
            normalizer = DialectNormalizer(),
            executor = ToolExecutor(handler),
            routeWithModel = { _, _, _ ->
                modelCalled = true
                """{"function_calls":[],"confidence":0.0}"""
            },
            getScreenSnapshot = {
                screenQueried = true
                "com.android.launcher" to "[]"
            }
        )

        val state = controller.processCommand("torch on kar")
        assertEquals("turn on flashlight", state.lastNormalizedCommand)
        assertEquals("REFLEX_EXECUTE (1.00)", state.lastDecision)
        assertEquals(false, modelCalled)
        assertEquals(false, screenQueried)
        assertEquals(listOf("toggle_system(flashlight=on)"), handler.executed)
    }

    @Test
    fun highConfidenceModelCallStillAutoExecutes() {
        val handler = FakeHandler()
        var seenTranscript = ""
        val controller = AgentLoopController(
            router = ConfidenceRouter(),
            normalizer = DialectNormalizer(),
            executor = ToolExecutor(handler),
            routeWithModel = { transcript, _, _ ->
                seenTranscript = transcript
                """{"function_calls":[{"name":"click_node","arguments":{"id":7}}],"confidence":0.92}"""
            },
            getScreenSnapshot = { "com.android.settings" to """[[7,"Wi-Fi","button",100,200]]""" }
        )

        val state = controller.processCommand("wifi daba do")
        assertEquals("wifi click", seenTranscript)
        assertTrue(state.lastDecision.startsWith("AUTO_EXECUTE"))
        assertEquals(listOf("click_node(7)"), handler.executed)
    }

    @Test
    fun reflexScrollStillRespectsPackageGuard() {
        val handler = FakeHandler()
        val controller = AgentLoopController(
            router = ConfidenceRouter(),
            normalizer = DialectNormalizer(),
            executor = ToolExecutor(handler),
            routeWithModel = { _, _, _ -> error("Model must not be called for reflex scroll") },
            getScreenSnapshot = { "com.phonepe.app" to "[]" }
        )

        val blocked = controller.processCommand("scroll down")
        assertTrue(blocked.lastDecision.startsWith("BLOCKED"))
        assertTrue(handler.executed.isEmpty())
    }

    @Test
    fun reflexOpenAppAndCapturePhotoWorkAndGuardBlocksCapture() {
        val handler = FakeHandler()
        var currentPkg = "com.android.camera"
        val controller = AgentLoopController(
            router = ConfidenceRouter(),
            normalizer = DialectNormalizer(),
            executor = ToolExecutor(handler),
            routeWithModel = { _, _, _ -> error("Model must not be called for reflex app/shutter") },
            getScreenSnapshot = { currentPkg to "[]" }
        )

        val openState = controller.processCommand("Open WhatsApp")
        assertEquals("REFLEX_EXECUTE (1.00)", openState.lastDecision)

        val photoState = controller.processCommand("Click a photo")
        assertEquals("REFLEX_EXECUTE (1.00)", photoState.lastDecision)

        currentPkg = "com.phonepe.app"
        val blocked = controller.processCommand("take a photo")
        assertTrue(blocked.lastDecision.startsWith("BLOCKED"))
        assertEquals(listOf("launch_app(whatsapp)", "capture_photo(shutter)"), handler.executed)
    }

    @Test
    fun multiStepExecutesSequentiallyWithDelaysAndHaltsOnRiskyTap() {
        val handler = FakeHandler()
        val waited = mutableListOf<String>()
        val controller = AgentLoopController(
            router = ConfidenceRouter(),
            normalizer = DialectNormalizer(),
            executor = ToolExecutor(handler),
            routeWithModel = { _, _, _ -> error("Model must not be called for reflex multi-step") },
            getScreenSnapshot = { "com.google.android.youtube" to "[]" },
            waitBetweenSteps = { waited.add(it) }
        )

        val closeAndOpen = controller.processCommand("close YouTube and open WhatsApp and message Rahul hi and bye")
        assertEquals("MULTI_STEP (3/3)", closeAndOpen.lastDecision)
        assertEquals(
            listOf("global_action(home)", "launch_app(whatsapp)", "draft_message(rahul:hi and bye)"),
            handler.executed
        )
        assertEquals(listOf("global_action", "launch_app"), waited)

        val risky = controller.processCommand("tap send")
        assertTrue(risky.lastDecision.startsWith("CONFIRM"))
        assertNotNull(risky.pendingPrompt)
    }

    @Test
    fun fiveStepYoutubeReelsWhatsappMarsKoliRunsAllSteps() {
        val handler = FakeHandler()
        val controller = AgentLoopController(
            router = ConfidenceRouter(),
            normalizer = DialectNormalizer(),
            executor = ToolExecutor(handler),
            routeWithModel = { _, _, _ -> error("Model must not be called for reflex 5-step") },
            getScreenSnapshot = { "com.google.android.youtube" to "[]" }
        )

        val state = controller.processCommand(
            "first open YouTube and then go to Reels page and then close YouTube and then open WhatsApp and message my friend Mars Koli, 'Hi'"
        )
        assertEquals("MULTI_STEP (5/5)", state.lastDecision)
        assertEquals(
            listOf(
                "launch_app(youtube)",
                "click_label(Reels)",
                "global_action(home)",
                "launch_app(whatsapp)",
                "draft_message(mars koli:hi)"
            ),
            handler.executed
        )
    }

    @Test
    fun confirmationNotificationShowsAndDismissesOnResolve() {
        val handler = FakeHandler()
        val events = mutableListOf<String?>()
        val controller = AgentLoopController(
            router = ConfidenceRouter(),
            normalizer = DialectNormalizer(),
            executor = ToolExecutor(handler),
            routeWithModel = { _, _, _ -> """{"function_calls":[],"confidence":0.0}""" },
            getScreenSnapshot = { "com.whatsapp" to "[]" },
            onConfirmationChanged = { events.add(it) }
        )

        controller.processCommand("tap send")
        assertEquals(1, events.size)
        assertNotNull(events[0])

        controller.cancelPending()
        assertEquals(2, events.size)
        assertNull(events[1])

        controller.processCommand("tap send")
        controller.confirmPending()
        assertNotNull(events[2])
        assertNull(events[3])
    }

    @Test
    fun mediumConfidenceMutatingActionWaitsForConfirmOrCancelInDialect() {
        val handler = FakeHandler()
        val spokenPrompts = mutableListOf<String>()
        val controller = AgentLoopController(
            router = ConfidenceRouter(),
            normalizer = DialectNormalizer(),
            executor = ToolExecutor(handler),
            routeWithModel = { _, _, _ ->
                """{"function_calls":[{"name":"click_node","arguments":{"id":3}}],"confidence":0.55}"""
            },
            getScreenSnapshot = { "com.android.settings" to """[[3,"Send","button",100,200]]""" },
            onSpeakPrompt = { spokenPrompts.add(it) }
        )

        val pending = controller.processCommand("click send")
        assertTrue(pending.lastDecision.startsWith("CONFIRM"))
        assertNotNull(pending.pendingPrompt)
        assertEquals(1, spokenPrompts.size)
        assertTrue(handler.executed.isEmpty())

        // Unrelated utterance keeps confirmation pending without executing.
        val retry = controller.processCommand("hmm maybe")
        assertEquals("CONFIRM_RETRY", retry.lastDecision)
        assertNotNull(retry.pendingPrompt)
        assertTrue(handler.executed.isEmpty())

        // Belgaum Hindi affirmative executes pending tool.
        val confirmed = controller.processCommand("haan")
        assertTrue(confirmed.lastDecision.startsWith("CONFIRMED"))
        assertNull(confirmed.pendingPrompt)
        assertEquals(listOf("click_node(3)"), handler.executed)

        // Start another pending call and cancel with Marathi negative.
        controller.processCommand("click send")
        val cancelled = controller.processCommand("nako")
        assertEquals("CANCELLED", cancelled.lastDecision)
        assertNull(cancelled.pendingPrompt)
        assertEquals(1, handler.executed.size)
    }

    @Test
    fun blocksSensitivePackagesBeforeExecutionAndFallsBackOnLowConfidence() {
        val handler = FakeHandler()
        var currentPkg = "com.phonepe.app"
        var responseJson = """{"function_calls":[{"name":"click_node","arguments":{"id":1}}],"confidence":0.99}"""
        val controller = AgentLoopController(
            router = ConfidenceRouter(),
            normalizer = DialectNormalizer(),
            executor = ToolExecutor(handler),
            routeWithModel = { _, _, _ -> responseJson },
            getScreenSnapshot = { currentPkg to """[[1,"Pay","button",100,200]]""" }
        )

        val blocked = controller.processCommand("click pay")
        assertTrue(blocked.lastDecision.startsWith("BLOCKED"))
        assertTrue(handler.executed.isEmpty())

        currentPkg = "com.android.settings"
        responseJson = """{"function_calls":[],"confidence":0.10}"""
        val fallback = controller.processCommand("what is the weather")
        assertTrue(fallback.lastDecision.startsWith("FALLBACK"))
        assertTrue(handler.executed.isEmpty())
    }

    @Test
    fun invokesFallbackCallbackAndFormatsResult() {
        val handler = FakeHandler()
        var fallbackInput = ""
        var replyJson = """{"text":"Today feels warm and clear."}"""
        val controller = AgentLoopController(
            router = ConfidenceRouter(),
            normalizer = DialectNormalizer(),
            executor = ToolExecutor(handler),
            routeWithModel = { _, _, _ -> """{"function_calls":[],"confidence":0.05}""" },
            getScreenSnapshot = { "com.android.launcher" to "[]" },
            onFallback = { _, normalized, _ ->
                fallbackInput = normalized
                replyJson
            }
        )

        val okState = controller.processCommand("tell me a short joke")
        assertEquals("tell me a short joke", fallbackInput)
        assertTrue(okState.lastDecision.startsWith("FALLBACK"))
        assertEquals("Today feels warm and clear.", okState.lastActionResult)

        replyJson = """{"ok":false,"error_code":"LOW_MEMORY_HEADROOM","message":"Insufficient RAM"}"""
        val errState = controller.processCommand("explain quantum physics")
        assertEquals("LOW_MEMORY_HEADROOM: Insufficient RAM", errState.lastActionResult)
        assertEquals("""{"function_calls":[],"confidence":0.05}""", errState.lastRouteRaw)
    }

    @Test
    fun dialectHandlesTorchAndHinglishVariants() {
        val normalizer = DialectNormalizer()
        assertEquals("turn on flashlight", normalizer.normalize("torch on").normalized)
        assertEquals("turn on flashlight", normalizer.normalize("torch on krr").normalized)
        assertEquals("turn off flashlight", normalizer.normalize("torch off").normalized)
    }
}
