package com.jarvis.core.audio

import kotlin.math.abs

/**
 * Pure-Kotlin PCM-16 -> Float32 preprocessor for Whisper STT:
 * - Prepends [leadingPadMs] and appends [trailingPadMs] of silence so fast start/end
 *   words ("hi", "off", "on", "ok") are never clipped by Whisper's mel frame boundary.
 * - Applies gentle clamped peak gain normalization toward [targetPeak] when speech
 *   is quiet (e.g., conversational voice at arm's length), without amplifying silence/noise.
 */
object AudioPreprocess {
    const val DEFAULT_TARGET_PEAK = 0.72f
    const val DEFAULT_MAX_GAIN = 3.5f
    const val MIN_NORMALIZE_PEAK = 0.04f // ~1310 PCM amplitude; skips pure silence/hiss.
    const val DEFAULT_LEADING_PAD_MS = 100
    const val DEFAULT_TRAILING_PAD_MS = 300
    private const val INV_32768 = 1.0f / 32768.0f

    fun prepareForWhisper(
        pcmSamples: ShortArray,
        sampleRate: Int = VadChunker.SAMPLE_RATE_HZ,
        leadingPadMs: Int = DEFAULT_LEADING_PAD_MS,
        trailingPadMs: Int = DEFAULT_TRAILING_PAD_MS,
        targetPeak: Float = DEFAULT_TARGET_PEAK,
        maxGain: Float = DEFAULT_MAX_GAIN
    ): FloatArray {
        if (pcmSamples.isEmpty()) return FloatArray(0)

        val leadSamples = ((sampleRate.toLong() * leadingPadMs) / 1000L).toInt().coerceAtLeast(0)
        val trailSamples = ((sampleRate.toLong() * trailingPadMs) / 1000L).toInt().coerceAtLeast(0)
        val totalLen = (leadSamples + pcmSamples.size + trailSamples).coerceAtMost(VadChunker.HARD_MAX_SAMPLES)
        val usablePcm = (totalLen - leadSamples).coerceIn(0, pcmSamples.size)

        var maxAbs = 0f
        for (i in 0 until usablePcm) {
            val v = abs(pcmSamples[i].toFloat() * INV_32768)
            if (v > maxAbs) maxAbs = v
        }

        val gain = if (maxAbs in MIN_NORMALIZE_PEAK..targetPeak) {
            (targetPeak / maxAbs).coerceIn(1.0f, maxGain)
        } else {
            1.0f
        }

        val out = FloatArray(totalLen)
        for (i in 0 until usablePcm) {
            out[leadSamples + i] = (pcmSamples[i].toFloat() * INV_32768 * gain).coerceIn(-1.0f, 1.0f)
        }
        return out
    }
}
