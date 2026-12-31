package com.jarvis.core

import com.jarvis.core.agent.LiteRtPromptHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiteRtPromptHelperTest {
    @Test
    fun buildsCleanPromptWithActiveAppAndParsesStructuredReply() {
        val prompt = LiteRtPromptHelper.buildCleanPrompt("opn watsap msg momma", "com.whatsapp")
        assertTrue(prompt.contains("com.whatsapp"))
        assertTrue(prompt.contains("opn watsap msg momma"))

        val parsed = LiteRtPromptHelper.parseCleanResponse(
            "INTENT: open whatsapp and message mumma\nANSWER: Opening WhatsApp to message Mumma.",
            "fallback"
        )
        assertEquals("open whatsapp and message mumma", parsed.intent)
        assertEquals("Opening WhatsApp to message Mumma.", parsed.answer)
    }

    @Test
    fun handlesUnstructuredOrErrorFallbackOutput() {
        val parsed = LiteRtPromptHelper.parseCleanResponse("open settings", "raw")
        assertEquals("open settings", parsed.intent)

        val err = LiteRtPromptHelper.formatFallbackReply(
            """{"ok":false,"error_code":"NO_FALLBACK_MODEL","message":"Import gemma-4-E2B-it.litertlm"}"""
        )
        assertTrue(err.contains("NO_FALLBACK_MODEL"))

        val ok = LiteRtPromptHelper.formatFallbackReply("""{"ok":true,"text":"Hello from Gemma 4"}""")
        assertEquals("Hello from Gemma 4", ok)
    }

    @Test
    fun detectsMixedScriptGibberishButAllowsEnglishAndHindi() {
        assertTrue(LiteRtPromptHelper.isLikelyGibberish("इन跳转Цена2Shaw Chopra 論 『Само misery"))
        org.junit.Assert.assertFalse(LiteRtPromptHelper.isLikelyGibberish("Hey! How can I help you today?"))
        org.junit.Assert.assertFalse(LiteRtPromptHelper.isLikelyGibberish("Theek hai yaar, main flashlight on kar deta hoon."))
        org.junit.Assert.assertFalse(LiteRtPromptHelper.isLikelyGibberish("नमस्ते, मैं लिली हूँ — आज कैसे मदद करूँ?"))
    }
}
