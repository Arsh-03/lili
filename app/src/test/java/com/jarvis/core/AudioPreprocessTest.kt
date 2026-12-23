package com.jarvis.core

import com.jarvis.core.audio.AudioPreprocess
import com.jarvis.core.audio.VadChunker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class AudioPreprocessTest {
    @Test
    fun padsLeadingAndTrailingSilenceAndNormalizesQuietSpeech() {
        val quiet = ShortArray(16_000) { if (it % 2 == 0) 4_000 else -4_000 } // ~0.122 peak
        val out = AudioPreprocess.prepareForWhisper(quiet, sampleRate = 16_000)

        // 100ms lead (1600) + 1000ms audio (16000) + 300ms trail (4800) = 22400
        assertEquals(22_400, out.size)
        for (i in 0 until 1_600) assertEquals(0f, out[i], 0.0001f)
        for (i in 17_600 until 22_400) assertEquals(0f, out[i], 0.0001f)

        val peak = out.maxOf { abs(it) }
        assertTrue("Expected boosted peak near target, got $peak", peak in 0.40f..0.75f)
    }

    @Test
    fun skipsBoostingPureSilenceAndCapsAtMaxSamples() {
        val hiss = ShortArray(1_000) { 200 } // < MIN_NORMALIZE_PEAK
        val hissOut = AudioPreprocess.prepareForWhisper(hiss, sampleRate = 16_000)
        val rawExpected = 200f / 32768f
        assertEquals(rawExpected, hissOut[1_600], 0.0005f)

        val huge = ShortArray(VadChunker.HARD_MAX_SAMPLES) { 5_000 }
        val hugeOut = AudioPreprocess.prepareForWhisper(huge, sampleRate = 16_000)
        assertEquals(VadChunker.HARD_MAX_SAMPLES, hugeOut.size)
        assertEquals(0, AudioPreprocess.prepareForWhisper(ShortArray(0)).size)
    }
}
