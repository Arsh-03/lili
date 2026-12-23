package com.jarvis.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DictationPipelineTest {
    @Test
    fun cleanRawSurfaceStripsFillers() {
        assertEquals("turn on flashlight", DictationPipeline.cleanRawSurface("um, hey lili turn on flashlight"))
        assertEquals("remind me to call mumma", DictationPipeline.cleanRawSurface("uh accha remind me to call mumma"))
    }

    @Test
    fun offlineFallbackExtractsNoteAndReminderSuggestions() {
        val noteRes = DictationPipeline.offlineFallback("note down buy milk tomorrow")
        assertFalse(noteRes.usedDeepBrain)
        assertEquals("buy milk tomorrow", noteRes.suggestedNote)
        assertTrue(noteRes.answer.contains("note", ignoreCase = true))

        val remRes = DictationPipeline.offlineFallback("remind me to send deck at 5 pm")
        assertEquals("send deck at 5 pm", remRes.suggestedReminder)
        assertTrue(remRes.answer.contains("reminder", ignoreCase = true))
    }

    @Test
    fun fromDeepBrainWrapsCleanInterpretation() {
        val res = DictationPipeline.fromDeepBrain(
            rawText = "yaar kal shaam ko doctor call yaad dila",
            interpreted = LiteRtPromptHelper.CleanInterpretation(
                intent = "remind me to call doctor tomorrow evening",
                answer = "Sure, I can save that reminder for tomorrow evening."
            )
        )
        assertTrue(res.usedDeepBrain)
        assertEquals("remind me to call doctor tomorrow evening", res.cleanedIntent)
        assertEquals("call doctor tomorrow evening", res.suggestedReminder)
    }

    @Test
    fun liteRtPromptHelperInjectsPersona() {
        val cleanSys = LiteRtPromptHelper.buildCleanSystemPrompt("Keep it playful.")
        assertTrue(cleanSys.contains("INTENT:"))
        assertTrue(cleanSys.contains("Keep it playful."))

        val draftSys = LiteRtPromptHelper.buildDraftSystemPrompt("Short Hinglish tone.")
        assertTrue(draftSys.contains("Short Hinglish tone."))
    }
}
