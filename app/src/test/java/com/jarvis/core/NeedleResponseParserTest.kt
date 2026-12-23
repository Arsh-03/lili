package com.jarvis.core

import com.jarvis.core.agent.NeedleResponseParser
import com.jarvis.core.agent.ToolRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NeedleResponseParserTest {
    @Test
    fun parsesStandardFunctionCallsWithObjectArguments() {
        val raw = """
            {
              "function_calls": [
                {"name": "scroll_screen", "arguments": {"direction": "down"}}
              ],
              "confidence": 0.91
            }
        """.trimIndent()
        val parsed = NeedleResponseParser.parse(raw)
        assertEquals(1, parsed.functionCalls.size)
        assertEquals(ToolRegistry.SCROLL_SCREEN, parsed.functionCalls[0].name)
        assertEquals("""{"direction":"down"}""", parsed.functionCalls[0].argsJson)
        assertEquals(0.91, parsed.confidence, 0.001)
    }

    @Test
    fun parsesToolCallsWithStringifiedArgsAndDefaultsMissingConfidenceSafely() {
        val raw = """
            {
              "tool_calls": [
                {"name": "click_node", "args": "{\"id\":3}"}
              ]
            }
        """.trimIndent()
        val parsed = NeedleResponseParser.parse(raw)
        assertEquals(1, parsed.functionCalls.size)
        assertEquals(ToolRegistry.CLICK_NODE, parsed.functionCalls[0].name)
        assertEquals("""{"id":3}""", parsed.functionCalls[0].argsJson)
        // Missing confidence must default to confirmation range (0.50), not auto-execute.
        assertEquals(0.50, parsed.confidence, 0.001)
    }

    @Test
    fun returnsEmptyZeroConfidenceOnErrorsAndMalformedOutput() {
        val err = NeedleResponseParser.parse("""{"ok":false,"error_code":"ROUTE_FAILED","message":"boom"}""")
        assertTrue(err.functionCalls.isEmpty())
        assertEquals(0.0, err.confidence, 0.001)

        val bad = NeedleResponseParser.parse("not json at all")
        assertTrue(bad.functionCalls.isEmpty())
        assertEquals(0.0, bad.confidence, 0.001)

        val empty = NeedleResponseParser.parse("")
        assertTrue(empty.functionCalls.isEmpty())
        assertEquals(0.0, empty.confidence, 0.001)
    }

    @Test
    fun parsesRealNeedle3EnvelopeWithNullErrorCode() {
        val real = """
            {"type":"call","success":true,"error":null,"error_code":null,"reason":null,"function_calls":[{"name":"toggle_system","arguments":{"setting":"flashlight","state":"on"}}],"suppressed_calls":[],"reasoning":"\"turn on flashlight\" -> flashlight on","confidence":0.92}
        """.trimIndent()
        val parsed = NeedleResponseParser.parse(real)
        assertEquals(1, parsed.functionCalls.size)
        assertEquals(ToolRegistry.TOGGLE_SYSTEM, parsed.functionCalls[0].name)
        assertEquals(0.92, parsed.confidence, 0.001)
    }
}
