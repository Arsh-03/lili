package com.jarvis.core.audio

import kotlin.math.sqrt

/**
 * Optional pluggable wake-word detector interface (e.g., future openWakeWord ONNX integration).
 * Return true to arm speech capture when running in wake-word mode.
 */
interface WakeWordDetector {
    fun detect(frame: ShortArray): Boolean
}

/**
 * Lightweight RMS energy Voice Activity Detector + chunker for Whistle STT.
 * Strictly enforces Whistle's <30-second clip ceiling (480,000 samples at 16 kHz mono PCM).
 */
class VadChunker(
    private val sampleRate: Int = SAMPLE_RATE_HZ,
    private val speechThresholdRms: Double = 450.0,
    private val silenceHangoverMs: Int = 700,
    private val minSpeechMs: Int = 250,
    private val maxClipMs: Int = 29_500
) {
    companion object {
        const val SAMPLE_RATE_HZ = 16_000
        const val HARD_MAX_SAMPLES = SAMPLE_RATE_HZ * 30 // 480,000 samples (30s)
    }

    private val maxClipSamples: Int =
        ((sampleRate.toLong() * maxClipMs) / 1000L).toInt().coerceAtMost(HARD_MAX_SAMPLES)
    private val minSpeechSamples: Int = ((sampleRate.toLong() * minSpeechMs) / 1000L).toInt()
    private val silenceHangoverSamples: Int = ((sampleRate.toLong() * silenceHangoverMs) / 1000L).toInt()

    private var buffer = ShortArray(maxClipSamples)
    private var bufferLength = 0
    private var speechSamples = 0
    private var isSpeaking = false
    private var trailingSilenceSamples = 0

    var lastRms: Double = 0.0
        private set

    /**
     * Feeds a mono PCM-16 frame. Returns a completed speech chunk when either:
     * 1. A natural pause exceeds [silenceHangoverMs], or
     * 2. The clip reaches [maxClipMs] (<30s strict Whistle ceiling).
     */
    fun processFrame(frame: ShortArray, count: Int = frame.size): ShortArray? {
        if (count <= 0) return null
        val safeCount = count.coerceAtMost(frame.size)
        val rms = computeRms(frame, safeCount)
        lastRms = rms
        val frameIsSpeech = rms >= speechThresholdRms

        if (!isSpeaking) {
            if (!frameIsSpeech) return null
            isSpeaking = true
            trailingSilenceSamples = 0
            bufferLength = 0
            speechSamples = 0
        }

        val remaining = maxClipSamples - bufferLength
        val toCopy = safeCount.coerceAtMost(remaining)
        System.arraycopy(frame, 0, buffer, bufferLength, toCopy)
        bufferLength += toCopy

        if (frameIsSpeech) {
            trailingSilenceSamples = 0
            speechSamples += toCopy
        } else {
            trailingSilenceSamples += safeCount
        }

        // Force flush before exceeding Whistle's 30s limit.
        if (bufferLength >= maxClipSamples) {
            return flushChunk(ignoreMinLength = true)
        }

        // Flush on natural speech pause.
        if (trailingSilenceSamples >= silenceHangoverSamples) {
            return flushChunk(ignoreMinLength = false)
        }

        return null
    }

    /** Manually flushes any active utterance (e.g., when user stops listening). */
    fun flush(): ShortArray? {
        if (!isSpeaking || bufferLength == 0) {
            reset()
            return null
        }
        return flushChunk(ignoreMinLength = false)
    }

    fun reset() {
        bufferLength = 0
        speechSamples = 0
        isSpeaking = false
        trailingSilenceSamples = 0
        lastRms = 0.0
    }

    private fun flushChunk(ignoreMinLength: Boolean): ShortArray? {
        val len = bufferLength
        val valid = ignoreMinLength || speechSamples >= minSpeechSamples
        val chunk = if (valid && len > 0) buffer.copyOf(len) else null
        bufferLength = 0
        speechSamples = 0
        isSpeaking = false
        trailingSilenceSamples = 0
        return chunk
    }

    private fun computeRms(frame: ShortArray, count: Int): Double {
        var sumSq = 0.0
        for (i in 0 until count) {
            val s = frame[i].toDouble()
            sumSq += s * s
        }
        return sqrt(sumSq / count.toDouble())
    }
}
