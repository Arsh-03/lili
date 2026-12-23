package com.jarvis.core

import com.jarvis.core.agent.MultiStepPlanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiStepPlannerTest {
    @Test
    fun splitsCompoundCommandsAndPreservesSingleCommands() {
        assertEquals(
            listOf("close YouTube", "open WhatsApp"),
            MultiStepPlanner.split("close YouTube and open WhatsApp.")
        )
        assertEquals(
            listOf("open YouTube", "go to Shorts"),
            MultiStepPlanner.split("open YouTube, then go to Shorts!")
        )
        assertEquals(
            listOf("open YouTube", "go to shorts"),
            MultiStepPlanner.split("open YouTube shorts")
        )
        assertEquals(
            listOf("turn on do not disturb"),
            MultiStepPlanner.split("turn on do not disturb")
        )
        assertEquals(
            listOf("open WhatsApp"),
            MultiStepPlanner.split("open WhatsApp")
        )
        assertTrue(MultiStepPlanner.split("   ").isEmpty())
    }

    @Test
    fun handlesFiveStepRealUserPromptWithoutDroppingLastStep() {
        val steps = MultiStepPlanner.split(
            "first open YouTube and then go to Reels page and then close YouTube and then open WhatsApp and message my friend Mars Koli, 'Hi'"
        )
        assertEquals(
            listOf(
                "open YouTube",
                "go to Reels page",
                "close YouTube",
                "open WhatsApp",
                "message my friend Mars Koli, 'Hi'"
            ),
            steps
        )
    }

    @Test
    fun doesNotSplitOrOrNonVerbAndOrMessageBody() {
        assertEquals(
            listOf("open YouTube shorts and music"),
            MultiStepPlanner.split("open YouTube shorts and music")
        )
        assertEquals(
            listOf("open WhatsApp or Telegram"),
            MultiStepPlanner.split("open WhatsApp or Telegram")
        )
        assertEquals(
            listOf("open WhatsApp", "message Rahul hi I will come and see you"),
            MultiStepPlanner.split("open WhatsApp and message Rahul hi I will come and see you")
        )
        assertEquals(
            listOf("message Mom dinner and tea"),
            MultiStepPlanner.split("message Mom dinner and tea")
        )
    }

    @Test
    fun capsPlanAtSixSteps() {
        val steps = MultiStepPlanner.split(
            "go home and open camera and click photo and scroll down and go back and open settings and open recents"
        )
        assertEquals(MultiStepPlanner.MAX_STEPS, steps.size)
    }
}
