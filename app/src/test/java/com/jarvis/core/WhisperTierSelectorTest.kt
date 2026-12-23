package com.jarvis.core

import com.jarvis.core.audio.WhisperTier
import com.jarvis.core.audio.WhisperTierPolicy
import com.jarvis.core.audio.WhisperTierSelector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WhisperTierSelectorTest {
    @Test
    fun autoModeUsesHysteresisBandBetweenSmallAndBase() {
        // From idle/base, needs >= 2200 MB to promote to small.
        val stayBase = WhisperTierSelector.select(
            policy = WhisperTierPolicy.AUTO,
            currentTier = WhisperTier.BASE,
            hasBase = true,
            hasSmall = true,
            availableSystemMb = 2_000L,
            isLowMemory = false
        )
        assertEquals(WhisperTier.BASE, stayBase.tier)

        val promoteSmall = WhisperTierSelector.select(
            policy = WhisperTierPolicy.AUTO,
            currentTier = WhisperTier.BASE,
            hasBase = true,
            hasSmall = true,
            availableSystemMb = 2_300L,
            isLowMemory = false
        )
        assertEquals(WhisperTier.SMALL, promoteSmall.tier)

        // Already on small: stays on small down to 1800 MB (no thrashing in 1800..2200 band).
        val staySmall = WhisperTierSelector.select(
            policy = WhisperTierPolicy.AUTO,
            currentTier = WhisperTier.SMALL,
            hasBase = true,
            hasSmall = true,
            availableSystemMb = 1_900L,
            isLowMemory = false
        )
        assertEquals(WhisperTier.SMALL, staySmall.tier)

        // Drops below 1800 MB -> demotes cleanly to base.
        val demoteBase = WhisperTierSelector.select(
            policy = WhisperTierPolicy.AUTO,
            currentTier = WhisperTier.SMALL,
            hasBase = true,
            hasSmall = true,
            availableSystemMb = 1_700L,
            isLowMemory = false
        )
        assertEquals(WhisperTier.BASE, demoteBase.tier)
    }

    @Test
    fun lowMemoryAndCriticalRamFallBackSafely() {
        val lowMemDemote = WhisperTierSelector.select(
            policy = WhisperTierPolicy.SMALL,
            currentTier = WhisperTier.SMALL,
            hasBase = true,
            hasSmall = true,
            availableSystemMb = 2_400L,
            isLowMemory = true
        )
        assertEquals(WhisperTier.BASE, lowMemDemote.tier)

        val criticalWhistle = WhisperTierSelector.select(
            policy = WhisperTierPolicy.AUTO,
            currentTier = WhisperTier.SMALL,
            hasBase = false,
            hasSmall = true,
            availableSystemMb = 1_000L,
            isLowMemory = false
        )
        assertNull(criticalWhistle.tier)
    }

    @Test
    fun manualPoliciesRespectAvailableModels() {
        assertEquals(
            WhisperTier.BASE,
            WhisperTierSelector.select(WhisperTierPolicy.BASE, WhisperTier.SMALL, true, true, 4_000L, false).tier
        )
        assertEquals(
            WhisperTier.BASE,
            WhisperTierSelector.select(WhisperTierPolicy.SMALL, null, true, false, 4_000L, false).tier
        )
        assertNull(
            WhisperTierSelector.select(WhisperTierPolicy.AUTO, null, false, false, 4_000L, false).tier
        )
    }
}
