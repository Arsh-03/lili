package com.jarvis.core

import com.jarvis.core.agent.ConfidenceRouter
import com.jarvis.core.agent.RouteDecision
import com.jarvis.core.agent.RouterResponse
import com.jarvis.core.agent.ToolCall
import com.jarvis.core.agent.ToolRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfidenceRouterTest {
    private val sampleCall = ToolCall(ToolRegistry.CLICK_NODE, """{"id":1}""")

    @Test
    fun highConfidenceAutoExecutes() {
        val router = ConfidenceRouter()
        val decision = router.decide(RouterResponse(listOf(sampleCall), 0.88), "com.android.settings")
        assertTrue(decision is RouteDecision.AutoExecute)
    }

    @Test
    fun mediumConfidenceRequestsConfirmationAndResolvesYesNo() {
        val router = ConfidenceRouter()
        val decision = router.decide(RouterResponse(listOf(sampleCall), 0.55), "com.android.settings")
        assertTrue(decision is RouteDecision.RequestConfirmation)
        assertTrue(router.hasPendingConfirmation())

        val confirmed = router.handleConfirmationTranscript("yes please")
        assertNotNull(confirmed)
        assertEquals(ToolRegistry.CLICK_NODE, confirmed!!.name)

        router.decide(RouterResponse(listOf(sampleCall), 0.50), "com.android.settings")
        assertNull(router.handleConfirmationTranscript("no"))
    }

    @Test
    fun lowConfidenceOrEmptyFallsBackToLlm() {
        val router = ConfidenceRouter()
        assertTrue(
            router.decide(RouterResponse(listOf(sampleCall), 0.20), "com.android.settings")
                is RouteDecision.FallbackToLlm
        )
        assertTrue(
            router.decide(RouterResponse(emptyList(), 0.99), "com.android.settings")
                is RouteDecision.FallbackToLlm
        )
    }

    @Test
    fun blockedPackageAlwaysAbortsEvenAtHighConfidence() {
        val router = ConfidenceRouter()
        val decision = router.decide(
            RouterResponse(listOf(sampleCall), 0.99),
            "com.phonepe.app"
        )
        assertTrue(decision is RouteDecision.BlockedByGuard)
    }

    @Test
    fun lowRiskToolsAutoExecuteAtMediumConfidenceWhileUiMutationsConfirm() {
        val router = ConfidenceRouter()
        val toggle = ToolCall(ToolRegistry.TOGGLE_SYSTEM, """{"setting":"flashlight","state":"on"}""")
        val scroll = ToolCall(ToolRegistry.SCROLL_SCREEN, """{"direction":"down"}""")
        val launch = ToolCall(ToolRegistry.LAUNCH_APP, """{"package_name":"settings"}""")
        val inspect = ToolCall(ToolRegistry.INSPECT_CAMERA, """{"query":"what is this"}""")
        val capture = ToolCall(ToolRegistry.CAPTURE_PHOTO, "{}")
        val globalHome = ToolCall(ToolRegistry.GLOBAL_ACTION, """{"action":"home"}""")
        val safeTab = ToolCall(ToolRegistry.CLICK_LABEL, """{"label":"Shorts"}""")
        val riskyTap = ToolCall(ToolRegistry.CLICK_LABEL, """{"label":"Send"}""")
        val draft = ToolCall(ToolRegistry.DRAFT_MESSAGE, """{"contact":"Rahul","message":"hi"}""")

        assertTrue(router.decide(RouterResponse(listOf(toggle), 0.50), "com.android.launcher") is RouteDecision.AutoExecute)
        assertTrue(router.decide(RouterResponse(listOf(scroll), 0.50), "com.android.settings") is RouteDecision.AutoExecute)
        assertTrue(router.decide(RouterResponse(listOf(launch), 0.50), "com.android.launcher") is RouteDecision.AutoExecute)
        assertTrue(router.decide(RouterResponse(listOf(inspect), 0.50), "com.android.launcher") is RouteDecision.AutoExecute)
        assertTrue(router.decide(RouterResponse(listOf(capture), 0.50), "com.android.camera") is RouteDecision.AutoExecute)
        assertTrue(router.decide(RouterResponse(listOf(globalHome), 0.50), "com.android.launcher") is RouteDecision.AutoExecute)
        assertTrue(router.decide(RouterResponse(listOf(safeTab), 0.50), "com.google.android.youtube") is RouteDecision.AutoExecute)
        assertTrue(router.decide(RouterResponse(listOf(draft), 0.50), "com.whatsapp") is RouteDecision.AutoExecute)

        // Risky button labels ALWAYS require confirmation even at 1.00 confidence.
        assertTrue(router.decide(RouterResponse(listOf(riskyTap), 1.00), "com.whatsapp") is RouteDecision.RequestConfirmation)

        // Low-risk scroll, capture, click_label & draft_message are still blocked in sensitive packages.
        assertTrue(router.decide(RouterResponse(listOf(scroll), 0.50), "com.phonepe.app") is RouteDecision.BlockedByGuard)
        assertTrue(router.decide(RouterResponse(listOf(capture), 0.50), "com.phonepe.app") is RouteDecision.BlockedByGuard)
        assertTrue(router.decide(RouterResponse(listOf(safeTab), 0.50), "com.phonepe.app") is RouteDecision.BlockedByGuard)
        assertTrue(router.decide(RouterResponse(listOf(draft), 0.50), "com.phonepe.app") is RouteDecision.BlockedByGuard)

        // Below confirmThreshold (<0.35), even low-risk calls still fall back.
        assertTrue(router.decide(RouterResponse(listOf(toggle), 0.20), "com.android.launcher") is RouteDecision.FallbackToLlm)

        // Mutating UI tap/type tools still require confirmation at 0.50.
        assertTrue(router.decide(RouterResponse(listOf(sampleCall), 0.50), "com.android.settings") is RouteDecision.RequestConfirmation)
    }
}
