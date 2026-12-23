package com.jarvis.core

import com.jarvis.core.agent.WakeGateResult
import com.jarvis.core.agent.WakePhraseGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WakePhraseGateTest {
    @Test
    fun matchesWakeVariantsAndExtractsCommand() {
        val cases = listOf(
            "Lili turn on flashlight" to "turn on flashlight",
            "Hey Lily, turn on the flashlight." to "turn on the flashlight",
            "ok lilly open whatsapp" to "open whatsapp",
            "Hi Leeli, scroll down!" to "scroll down",
            "लीली टॉर्च ऑन कर" to "टॉर्च ऑन कर",
            "I need help, hey lili open camera" to "open camera"
        )
        for ((input, expected) in cases) {
            val res = WakePhraseGate.filter(input)
            assertTrue("Expected WakeMatched for '$input', got $res", res is WakeGateResult.WakeMatched)
            assertEquals(expected, (res as WakeGateResult.WakeMatched).command)
        }
    }

    @Test
    fun detectsWakeOnlyAndIgnoresCasualConversation() {
        assertEquals(WakeGateResult.WakeOnly, WakePhraseGate.filter("Hey Lili"))
        assertEquals(WakeGateResult.WakeOnly, WakePhraseGate.filter("Lily!"))

        val ignored = listOf(
            "",
            "turn on flashlight",
            "Now I'm speaking to you and it says turn on flashlight",
            "open whatsapp",
            "what is the weather today"
        )
        for (phrase in ignored) {
            assertEquals("Expected Ignored for '$phrase'", WakeGateResult.Ignored, WakePhraseGate.filter(phrase))
        }
    }
}
