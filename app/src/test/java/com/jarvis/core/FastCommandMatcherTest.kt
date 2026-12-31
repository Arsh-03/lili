package com.jarvis.core

import com.jarvis.core.agent.FastCommandMatcher
import com.jarvis.core.agent.ToolRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FastCommandMatcherTest {
    @Test
    fun matchesFlashlightAndTorchVariantsIncludingWhisperFiller() {
        val onCases = listOf(
            "turn on flashlight",
            "Turn on the flashlight.",
            "Please turn on the flashlight!",
            "hey lili can you turn on the torch",
            "flashlight on",
            "torch on",
            "turn the flashlight on",
            "switch on torch"
        )
        for (phrase in onCases) {
            val call = FastCommandMatcher.match(phrase)
            assertNotNull("Expected match for '$phrase'", call)
            assertEquals(ToolRegistry.TOGGLE_SYSTEM, call!!.name)
            assertEquals("""{"setting":"flashlight","state":"on"}""", call.argsJson)
        }

        val offCases = listOf(
            "turn off flashlight",
            "turn off the torch.",
            "flashlight off please",
            "torch off"
        )
        for (phrase in offCases) {
            val call = FastCommandMatcher.match(phrase)
            assertNotNull("Expected match for '$phrase'", call)
            assertEquals(ToolRegistry.TOGGLE_SYSTEM, call!!.name)
            assertEquals("""{"setting":"flashlight","state":"off"}""", call.argsJson)
        }
    }

    @Test
    fun matchesWifiBluetoothDndScrollAppsAndInspect() {
        assertEquals(
            """{"setting":"wifi","state":"on"}""",
            FastCommandMatcher.match("turn on the wi-fi")?.argsJson
        )
        assertEquals(
            """{"setting":"bluetooth","state":"off"}""",
            FastCommandMatcher.match("bluetooth off")?.argsJson
        )
        assertEquals(
            """{"setting":"dnd","state":"on"}""",
            FastCommandMatcher.match("turn on do not disturb")?.argsJson
        )
        assertEquals(
            """{"setting":"dnd","state":"off"}""",
            FastCommandMatcher.match("turn off do not disturb")?.argsJson
        )
        assertEquals(
            """{"direction":"down"}""",
            FastCommandMatcher.match("scroll down")?.argsJson
        )
        assertEquals(
            """{"direction":"left"}""",
            FastCommandMatcher.match("swipe left")?.argsJson
        )
        assertEquals(
            """{"package_name":"settings"}""",
            FastCommandMatcher.match("open settings")?.argsJson
        )
        assertEquals(
            """{"package_name":"camera"}""",
            FastCommandMatcher.match("launch camera")?.argsJson
        )

        val inspect = FastCommandMatcher.match("inspect camera identify this object")
        assertNotNull(inspect)
        assertEquals(ToolRegistry.INSPECT_CAMERA, inspect!!.name)
        assertTrue(inspect.argsJson.contains("identify this object"))

        val whatsapp = FastCommandMatcher.match("Open WhatsApp")
        assertNotNull(whatsapp)
        assertEquals(ToolRegistry.LAUNCH_APP, whatsapp!!.name)
        assertEquals("""{"package_name":"whatsapp"}""", whatsapp.argsJson)

        val playStore = FastCommandMatcher.match("Please open the Play Store app.")
        assertNotNull(playStore)
        assertEquals(ToolRegistry.LAUNCH_APP, playStore!!.name)
        assertEquals("""{"package_name":"play store"}""", playStore.argsJson)

        for (shutterPhrase in listOf("Click a photo", "take a photo", "capture photo", "photo khicho")) {
            val shutter = FastCommandMatcher.match(shutterPhrase)
            assertNotNull("Expected shutter match for '$shutterPhrase'", shutter)
            assertEquals(ToolRegistry.CAPTURE_PHOTO, shutter!!.name)
        }

        assertEquals("""{"action":"home"}""", FastCommandMatcher.match("go home")?.argsJson)
        assertEquals("""{"action":"home"}""", FastCommandMatcher.match("close YouTube")?.argsJson)
        assertEquals("""{"action":"back"}""", FastCommandMatcher.match("go back")?.argsJson)
        assertEquals("""{"action":"recents"}""", FastCommandMatcher.match("switch app")?.argsJson)
        assertEquals("""{"action":"app_drawer"}""", FastCommandMatcher.match("open app drawer")?.argsJson)
        assertEquals("""{"direction":"down"}""", FastCommandMatcher.match("next reel")?.argsJson)
        assertEquals("""{"direction":"up"}""", FastCommandMatcher.match("previous short")?.argsJson)
        assertEquals("""{"label":"Shorts"}""", FastCommandMatcher.match("take me to shorts")?.argsJson)

        val draft = FastCommandMatcher.match("message Rahul hi there")
        assertNotNull(draft)
        assertEquals(ToolRegistry.DRAFT_MESSAGE, draft!!.name)
        assertTrue(draft.argsJson.contains("rahul"))
        assertTrue(draft.argsJson.contains("hi there"))

        val friendDraft = FastCommandMatcher.match("message my friend Mars Koli, 'Hi'")
        assertNotNull(friendDraft)
        assertEquals(ToolRegistry.DRAFT_MESSAGE, friendDraft!!.name)
        assertEquals("""{"contact":"mars koli","message":"hi"}""", friendDraft.argsJson)

        val openChat = FastCommandMatcher.match("message a person named Craze")
        assertNotNull(openChat)
        assertEquals(ToolRegistry.DRAFT_MESSAGE, openChat!!.name)
        assertEquals("""{"contact":"craze","message":""}""", openChat.argsJson)

        val mummaHi = FastCommandMatcher.match("message mumma hi")
        assertNotNull(mummaHi)
        assertEquals(ToolRegistry.DRAFT_MESSAGE, mummaHi!!.name)
        assertEquals("""{"contact":"mumma","message":"hi"}""", mummaHi.argsJson)

        val rahulHello = FastCommandMatcher.match("message rahul hello")
        assertNotNull(rahulHello)
        assertEquals(ToolRegistry.DRAFT_MESSAGE, rahulHello!!.name)
        assertEquals("""{"contact":"rahul","message":"hello"}""", rahulHello.argsJson)

        val namedTwoWord = FastCommandMatcher.match("message a person named Mars Koli")
        assertNotNull(namedTwoWord)
        assertEquals(ToolRegistry.DRAFT_MESSAGE, namedTwoWord!!.name)
        assertEquals("""{"contact":"mars koli","message":""}""", namedTwoWord.argsJson)

        val groupNamed = FastCommandMatcher.match("open a group chat named game")
        assertNotNull(groupNamed)
        assertEquals(ToolRegistry.DRAFT_MESSAGE, groupNamed!!.name)
        assertEquals("""{"contact":"game","message":""}""", groupNamed.argsJson)

        val groupShort = FastCommandMatcher.match("open group chat game")
        assertNotNull(groupShort)
        assertEquals(ToolRegistry.DRAFT_MESSAGE, groupShort!!.name)
        assertEquals("""{"contact":"game","message":""}""", groupShort.argsJson)

        val chatWith = FastCommandMatcher.match("open chat with mumma")
        assertNotNull(chatWith)
        assertEquals(ToolRegistry.DRAFT_MESSAGE, chatWith!!.name)
        assertEquals("""{"contact":"mumma","message":""}""", chatWith.argsJson)

        val homeTab = FastCommandMatcher.match("click on home page")
        assertNotNull(homeTab)
        assertEquals(ToolRegistry.CLICK_LABEL, homeTab!!.name)
        assertEquals("""{"label":"home"}""", homeTab.argsJson)
    }

    @Test
    fun rejectsNegationsAppSpecificAndUiMutations() {
        val rejected = listOf(
            "",
            "   ",
            "don't turn on flashlight",
            "do not turn on the torch",
            "please do not turn on do not disturb",
            "never scroll down",
            "not wifi on",
            "don't open whatsapp",
            "open settings and turn on wifi",
            "open menu",
            "open it",
            "click pay",
            "type hello world",
            "what is the weather today"
        )
        for (phrase in rejected) {
            assertNull("Expected null for '$phrase'", FastCommandMatcher.match(phrase))
        }
    }

    @Test
    fun matchesLockScreenCommands() {
        val phrases = listOf("lock phone", "lock screen", "phone lock kar", "screen band kar")
        for (phrase in phrases) {
            val call = FastCommandMatcher.match(phrase)
            assertEquals("Expected global_action for '$phrase'", ToolRegistry.GLOBAL_ACTION, call?.name)
            assertEquals("""{"action":"lock_screen"}""", call?.argsJson)
        }
    }

    @Test
    fun matchesSplitAppLaunchNameButStillRejectsMultiStepAnd() {
        val split = FastCommandMatcher.match("Open and tick gravity.")
        assertEquals(ToolRegistry.LAUNCH_APP, split?.name)
        assertEquals("""{"package_name":"and tick gravity"}""", split?.argsJson)

        val multiStep = FastCommandMatcher.match("open youtube and message rahul hi")
        assertNull("Multi-step 'and message' must still be rejected", multiStep)
    }
}
