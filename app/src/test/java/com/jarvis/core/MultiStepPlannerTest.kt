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
    fun keepsAndInsideMessageBodyIntact() {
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
    fun capsPlanAtFourSteps() {
        val steps = MultiStepPlanner.split("go home and open camera and click photo and scroll down and go back")
        assertEquals(MultiStepPlanner.MAX_STEPS, steps.size)
    }
}
