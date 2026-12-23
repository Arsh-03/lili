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
 * RMS energy Voice Activity Detector + chunker for Whistle STT.
 * - Keeps a 300 ms pre-roll ring buffer so the first syllable of a command is never clipped.
 * - Tracks an adaptive ambient noise floor so quiet rooms keep soft consonants and noisy rooms
 *   reduce false triggers.
 * - Strictly enforces Whistle's <30-second clip ceiling (480,000 samples at 16 kHz mono PCM).
 */
class VadChunker(
    private val sampleRate: Int = SAMPLE_RATE_HZ,
    private val speechThresholdRms: Double = 380.0,
    private val silenceHangoverMs: Int = 550,
    private val minSpeechMs: Int = 200,
    private val maxClipMs: Int = 29_500,
    private val preRollMs: Int = 400,
    private val adaptiveNoiseFloor: Boolean = true
) {
    companion object {
        const val SAMPLE_RATE_HZ = 16_000
        const val HARD_MAX_SAMPLES = SAMPLE_RATE_HZ * 30 // 480,000 samples (30s)
        private const val NOISE_MULTIPLIER = 2.6
        private const val MAX_ADAPTIVE_THRESHOLD = 1_800.0
    }

    private val maxClipSamples: Int =
        ((sampleRate.toLong() * maxClipMs) / 1000L).toInt().coerceAtMost(HARD_MAX_SAMPLES)
    private val minSpeechSamples: Int = ((sampleRate.toLong() * minSpeechMs) / 1000L).toInt()
    private val silenceHangoverSamples: Int = ((sampleRate.toLong() * silenceHangoverMs) / 1000L).toInt()
    private val preRollMaxSamples: Int = ((sampleRate.toLong() * preRollMs) / 1000L).toInt()

    private var buffer = ShortArray(maxClipSamples)
    private var bufferLength = 0
    private var speechSamples = 0
    private var isSpeaking = false
    private var trailingSilenceSamples = 0

    // Rolling pre-roll buffer preserving leading consonants before VAD triggers.
    private val preRollFrames = ArrayDeque<ShortArray>()
    private var preRollSampleCount = 0

    // Slowly adapting ambient RMS estimate (initialized modestly so quiet first utterances trigger).
    private var noiseFloorRms = 120.0

    var lastRms: Double = 0.0
        private set

    var activeThresholdRms: Double = speechThresholdRms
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

        val threshold = if (adaptiveNoiseFloor) {
            (noiseFloorRms * NOISE_MULTIPLIER)
                .coerceIn(speechThresholdRms, MAX_ADAPTIVE_THRESHOLD)
        } else {
            speechThresholdRms
        }
        activeThresholdRms = threshold
        val frameIsSpeech = rms >= threshold

        if (!isSpeaking) {
            if (!frameIsSpeech) {
                // Smoothly track ambient room noise only during non-speech frames.
                if (adaptiveNoiseFloor && rms > 0.0) {
                    noiseFloorRms = (noiseFloorRms * 0.90) + (rms * 0.10)
                }
                appendPreRoll(frame, safeCount)
                return null
            }
            isSpeaking = true
            trailingSilenceSamples = 0
            bufferLength = 0
            speechSamples = 0
            drainPreRollIntoBuffer()
        }

        val remaining = maxClipSamples - bufferLength
        val toCopy = safeCount.coerceAtMost(remaining)
        System.arraycopy(frame, 0, buffer, bufferLength, toCopy)
        bufferLength += toCopy

        if (frameIsSpeech) {
            trailingSilenceSamples = 0
            speechSamples += toCopy
            // If continuous energy stays high (>3s), slowly adapt noise floor upward so steady
            // background noise (fan, traffic, chatter) doesn't keep VAD stuck until maxClipMs.
            if (adaptiveNoiseFloor && bufferLength > sampleRate * 3 && rms < noiseFloorRms * 5.0) {
                noiseFloorRms = (noiseFloorRms * 0.96) + (rms * 0.04)
            }
        } else {
            trailingSilenceSamples += safeCount
        }

        // Force flush before exceeding max clip duration (8s for voice service, <30s Whistle limit).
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
        noiseFloorRms = 120.0
        activeThresholdRms = speechThresholdRms
        preRollFrames.clear()
        preRollSampleCount = 0
    }

    private fun appendPreRoll(frame: ShortArray, count: Int) {
        if (preRollMaxSamples <= 0) return
        val copy = frame.copyOf(count)
        preRollFrames.addLast(copy)
        preRollSampleCount += count
        while (preRollSampleCount > preRollMaxSamples && preRollFrames.isNotEmpty()) {
            val dropped = preRollFrames.removeFirst()
            preRollSampleCount -= dropped.size
        }
    }

    private fun drainPreRollIntoBuffer() {
        while (preRollFrames.isNotEmpty()) {
            val lead = preRollFrames.removeFirst()
            val remaining = maxClipSamples - bufferLength
            if (remaining <= 0) break
            val toCopy = lead.size.coerceAtMost(remaining)
            System.arraycopy(lead, 0, buffer, bufferLength, toCopy)
            bufferLength += toCopy
        }
        preRollSampleCount = 0
    }

    private fun flushChunk(ignoreMinLength: Boolean): ShortArray? {
        val len = bufferLength
        val valid = ignoreMinLength || speechSamples >= minSpeechSamples
        val chunk = if (valid && len > 0) buffer.copyOf(len) else null
        bufferLength = 0
        speechSamples = 0
        isSpeaking = false
        trailingSilenceSamples = 0
        preRollFrames.clear()
        preRollSampleCount = 0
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
