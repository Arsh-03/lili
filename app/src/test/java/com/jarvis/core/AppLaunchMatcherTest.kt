package com.jarvis.core

import com.jarvis.core.agent.AppLaunchMatcher
import com.jarvis.core.agent.LaunchableApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLaunchMatcherTest {
    private val installed = listOf(
        LaunchableApp("WhatsApp", "com.whatsapp"),
        LaunchableApp("WhatsApp Business", "com.whatsapp.w4b"),
        LaunchableApp("Play Store", "com.android.vending"),
        LaunchableApp("YouTube", "com.google.android.youtube"),
        LaunchableApp("Instagram", "com.instagram.android"),
        LaunchableApp("Chrome", "com.android.chrome"),
        LaunchableApp("Antigravity", "com.google.antigravity"),
        LaunchableApp("Spotify", "com.spotify.music")
    )

    @Test
    fun matchesExactLabelCompactPackageAndPrefix() {
        assertEquals("com.whatsapp", AppLaunchMatcher.findBestMatch("WhatsApp", installed)?.packageName)
        assertEquals("com.whatsapp", AppLaunchMatcher.findBestMatch("whatsapp", installed)?.packageName)
        assertEquals("com.whatsapp.w4b", AppLaunchMatcher.findBestMatch("com.whatsapp.w4b", installed)?.packageName)
        assertEquals("com.android.vending", AppLaunchMatcher.findBestMatch("playstore", installed)?.packageName)
        assertEquals("com.android.vending", AppLaunchMatcher.findBestMatch("Play Store", installed)?.packageName)
        assertEquals("com.google.android.youtube", AppLaunchMatcher.findBestMatch("you tube", installed)?.packageName)
        assertEquals("com.android.chrome", AppLaunchMatcher.findBestMatch("chrome", installed)?.packageName)
    }

    @Test
    fun matchesWhisperSplitAndPhoneticMisrecognitions() {
        val tickMatch = AppLaunchMatcher.findBestMatchWithReason("and tick gravity", installed)
        assertNotNull(tickMatch)
        assertEquals("com.google.antigravity", tickMatch?.app?.packageName)
        assertTrue((tickMatch?.score ?: 0) >= 72)

        assertEquals("com.google.antigravity", AppLaunchMatcher.findBestMatch("anti gravity", installed)?.packageName)
        assertEquals("com.google.antigravity", AppLaunchMatcher.findBestMatch("auntie gravity", installed)?.packageName)
        assertEquals("com.google.antigravity", AppLaunchMatcher.findBestMatch("integrity", installed)?.packageName)
        assertEquals("com.whatsapp", AppLaunchMatcher.findBestMatch("whats up", installed)?.packageName)
        assertEquals("com.spotify.music", AppLaunchMatcher.findBestMatch("spot if i", installed)?.packageName)
    }

    @Test
    fun returnsNullForMissingOrTinyQueries() {
        assertNull(AppLaunchMatcher.findBestMatch("nonexistent app", installed))
        assertNull(AppLaunchMatcher.findBestMatch("a", installed))
        assertNull(AppLaunchMatcher.findBestMatch("   ", installed))
        assertNull(AppLaunchMatcher.findBestMatch("whatsapp", emptyList()))
    }
}
