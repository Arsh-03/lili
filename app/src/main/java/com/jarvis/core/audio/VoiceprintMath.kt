package com.jarvis.core.audio

import kotlin.math.sqrt

/**
 * Pure-Kotlin vector math for offline speaker verification (voiceprint lock).
 */
object VoiceprintMath {
    fun l2Normalize(vec: FloatArray): FloatArray {
        if (vec.isEmpty()) return vec
        var sumSq = 0.0
        for (v in vec) {
            if (v.isFinite()) sumSq += v.toDouble() * v.toDouble()
        }
        val norm = sqrt(sumSq)
        if (norm <= 1e-12) return FloatArray(vec.size)
        return FloatArray(vec.size) { i ->
            val v = vec[i]
            if (v.isFinite()) (v.toDouble() / norm).toFloat() else 0f
        }
    }

    fun cosineSimilarity(a: FloatArray, b: FloatArray): Double {
        if (a.isEmpty() || b.isEmpty() || a.size != b.size) return 0.0
        var dot = 0.0
        var normA = 0.0
        var normB = 0.0
        for (i in a.indices) {
            val av = a[i].toDouble()
            val bv = b[i].toDouble()
            if (!av.isFinite() || !bv.isFinite()) return 0.0
            dot += av * bv
            normA += av * av
            normB += bv * bv
        }
        val denom = sqrt(normA) * sqrt(normB)
        if (denom <= 1e-12) return 0.0
        return (dot / denom).coerceIn(-1.0, 1.0)
    }

    /**
     * L2-normalizes each enrolled sample embedding, averages them, and L2-normalizes the centroid.
     */
    fun averageEmbeddings(samples: List<FloatArray>): FloatArray? {
        val valid = samples.filter { it.isNotEmpty() }
        if (valid.isEmpty()) return null
        val dim = valid.first().size
        val matching = valid.filter { it.size == dim }
        if (matching.isEmpty()) return null

        val sum = DoubleArray(dim)
        for (raw in matching) {
            val unit = l2Normalize(raw)
            for (i in 0 until dim) {
                sum[i] += unit[i].toDouble()
            }
        }
        val avg = FloatArray(dim) { i -> (sum[i] / matching.size.toDouble()).toFloat() }
        val unitCentroid = l2Normalize(avg)
        return if (cosineSimilarity(unitCentroid, unitCentroid) > 0.5) unitCentroid else null
    }

    fun serializeEmbedding(vec: FloatArray): String =
        vec.joinToString(",") { v -> if (v.isFinite()) v.toString() else "0.0" }

    fun deserializeEmbedding(encoded: String?): FloatArray? {
        if (encoded.isNullOrBlank()) return null
        val parts = encoded.split(',').mapNotNull { it.trim().toFloatOrNull() }
        if (parts.isEmpty()) return null
        val arr = parts.toFloatArray()
        return if (arr.all { it.isFinite() }) arr else null
    }

    fun isMatch(score: Double, threshold: Double): Boolean = score >= threshold
}
