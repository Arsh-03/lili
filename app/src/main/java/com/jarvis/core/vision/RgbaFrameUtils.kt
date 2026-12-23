package com.jarvis.core.vision

import com.jarvis.core.agent.MiniJson

data class PackedRgbaFrame(
    val bytes: ByteArray,
    val width: Int,
    val height: Int
)

/**
 * Pure-Kotlin helpers for preparing CameraX RGBA_8888 frames for Mirage (cactus_describe)
 * and summarizing Mirage JSON output cleanly. 100% JVM unit-testable.
 */
object RgbaFrameUtils {
    /**
     * Strips rowStride padding and non-4 pixelStride gaps into a tightly packed
     * `width * height * 4` RGBA buffer so Mirage never sees sheared scanlines.
     */
    fun packRgbaTightly(
        src: ByteArray,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int
    ): ByteArray {
        require(width > 0 && height > 0) { "Invalid frame dimensions: ${width}x$height" }
        val expectedBytes = width * height * 4
        if (pixelStride == 4 && rowStride == width * 4 && src.size >= expectedBytes) {
            return if (src.size == expectedBytes) src else src.copyOf(expectedBytes)
        }

        val out = ByteArray(expectedBytes)
        for (row in 0 until height) {
            val rowStart = row * rowStride
            val outRowStart = row * width * 4
            for (col in 0 until width) {
                val srcIdx = rowStart + col * pixelStride
                val dstIdx = outRowStart + col * 4
                if (srcIdx + 3 < src.size) {
                    out[dstIdx] = src[srcIdx]
                    out[dstIdx + 1] = src[srcIdx + 1]
                    out[dstIdx + 2] = src[srcIdx + 2]
                    out[dstIdx + 3] = src[srcIdx + 3]
                }
            }
        }
        return out
    }

    /**
     * Rotates a tightly packed RGBA buffer clockwise by 0, 90, 180, or 270 degrees
     * so portrait phone frames arrive upright for Mirage OCR and object grounding.
     */
    fun rotateRgba(
        src: ByteArray,
        width: Int,
        height: Int,
        rotationDegrees: Int
    ): PackedRgbaFrame {
        val norm = ((rotationDegrees % 360) + 360) % 360
        if (norm == 0) return PackedRgbaFrame(src, width, height)

        val (outW, outH) = if (norm == 90 || norm == 270) height to width else width to height
        val out = ByteArray(outW * outH * 4)

        for (y in 0 until height) {
            for (x in 0 until width) {
                val (nx, ny) = when (norm) {
                    90 -> (height - 1 - y) to x
                    180 -> (width - 1 - x) to (height - 1 - y)
                    270 -> y to (width - 1 - x)
                    else -> x to y
                }
                val srcIdx = (y * width + x) * 4
                val dstIdx = (ny * outW + nx) * 4
                out[dstIdx] = src[srcIdx]
                out[dstIdx + 1] = src[srcIdx + 1]
                out[dstIdx + 2] = src[srcIdx + 2]
                out[dstIdx + 3] = src[srcIdx + 3]
            }
        }
        return PackedRgbaFrame(out, outW, outH)
    }

    /**
     * Extracts a human-readable summary from raw `cactus_describe()` JSON output.
     * Falls back cleanly to raw trimmed text if Mirage returns a custom shape.
     */
    fun summarizeMirageJson(rawJson: String): String {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) return "Empty response from Mirage."

        val obj = MiniJson.parseObject(trimmed) ?: return trimmed
        if (obj.containsKey("error_code") || obj["ok"] == false) {
            val code = obj["error_code"]?.toString() ?: "ERROR"
            val msg = obj["message"]?.toString() ?: trimmed
            return "$code: $msg"
        }

        val text = listOf("description", "summary", "text", "caption", "result")
            .firstNotNullOfOrNull { key -> (obj[key] as? String)?.trim()?.takeIf { it.isNotEmpty() } }
        if (text != null) return text

        val objects = obj["objects"] as? List<*>
        if (!objects.isNullOrEmpty()) {
            val labels = objects.mapNotNull { entry ->
                when (entry) {
                    is String -> entry.trim().takeIf { it.isNotEmpty() }
                    is Map<*, *> -> (entry["label"] ?: entry["name"])?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                    else -> null
                }
            }
            if (labels.isNotEmpty()) {
                return "Detected: ${labels.distinct().joinToString(", ")}"
            }
        }

        return trimmed
    }
}
