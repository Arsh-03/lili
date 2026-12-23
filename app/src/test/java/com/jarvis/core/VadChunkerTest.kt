package com.jarvis.core

import com.jarvis.core.audio.VadChunker
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VadChunkerTest {
    private fun frameOf(amplitude: Short, size: Int = 1_600): ShortArray =
        ShortArray(size) { amplitude }

    @Test
    fun silenceNeverEmitsChunk() {
        val vad = VadChunker()
        repeat(20) {
            assertNull(vad.processFrame(frameOf(0)))
        }
    }

    @Test
    fun speechFollowedByPauseEmitsChunk() {
        val vad = VadChunker(silenceHangoverMs = 500, minSpeechMs = 200)
        // 400 ms speech
        repeat(4) { assertNull(vad.processFrame(frameOf(1200))) }
        // 400 ms silence (still under 500 ms hangover)
        repeat(4) { assertNull(vad.processFrame(frameOf(0))) }
        // 500 ms silence triggers flush
        val chunk = vad.processFrame(frameOf(0))
        assertNotNull(chunk)
        assertTrue(chunk!!.size <= VadChunker.HARD_MAX_SAMPLES)
    }

    @Test
    fun continuousSpeechEnforcesUnder30SecondCeiling() {
        val vad = VadChunker(maxClipMs = 29_500)
        var emitted: ShortArray? = null
        // Feed 32 seconds of continuous speech (320 * 100ms frames).
        for (i in 0 until 320) {
            val out = vad.processFrame(frameOf(1500))
            if (out != null) {
                emitted = out
                break
            }
        }
        assertNotNull(emitted)
        assertTrue(
            "Chunk must stay strictly under 30s (480,000 samples), got ${emitted!!.size}",
            emitted!!.size < VadChunker.HARD_MAX_SAMPLES
        )
    }

    @Test
    fun shortNoiseBurstIsDropped() {
        val vad = VadChunker(silenceHangoverMs = 300, minSpeechMs = 300)
        // Only 100 ms loud click (under minSpeechMs)
        assertNull(vad.processFrame(frameOf(2000)))
        var emitted: ShortArray? = null
        repeat(5) {
            val out = vad.processFrame(frameOf(0))
            if (out != null) emitted = out
        }
        assertNull(emitted)
    }

    @Test
    fun preservesPreRollAudioBeforeSpeechOnset() {
        val vad = VadChunker(silenceHangoverMs = 300, minSpeechMs = 200, preRollMs = 200)
        // 200 ms quiet lead-in (amplitude 100)
        repeat(2) { assertNull(vad.processFrame(frameOf(100))) }
        // 300 ms speech (amplitude 1500)
        repeat(3) { assertNull(vad.processFrame(frameOf(1500))) }
        // 300 ms silence to flush
        var chunk: ShortArray? = null
        repeat(3) {
            val out = vad.processFrame(frameOf(0))
            if (out != null) chunk = out
        }
        assertNotNull(chunk)
        // First sample should come from the quiet lead-in pre-roll buffer (100), not clipped speech.
        assertTrue("Expected pre-roll sample 100, got ${chunk!![0]}", chunk!![0] == 100.toShort())
    }

    @Test
    fun steadyBackgroundNoiseDoesNotStayStuckPastCap() {
        val vad = VadChunker(silenceHangoverMs = 400, minSpeechMs = 250, maxClipMs = 8_000)
        var flushedAtFrame = -1
        for (i in 0 until 90) {
            if (vad.processFrame(frameOf(600)) != null) {
                flushedAtFrame = i
                break
            }
        }
        assertTrue("Expected steady noise to flush within 8s, got frame $flushedAtFrame", flushedAtFrame in 1..80)
    }
}
