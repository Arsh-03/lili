package com.jarvis.core.vision

import com.jarvis.core.agent.MiniJson
import kotlin.math.min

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
    const val MIRAGE_INPUT_SIZE = 512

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
     * Center-crops to a square and bilinearly resizes to [targetSize]x[targetSize]
     * (Mirage's native conv stem is 512 px), avoiding aspect distortion and cutting RAM/latency.
     */
    fun centerCropResizeSquareRgba(
        src: ByteArray,
        width: Int,
        height: Int,
        targetSize: Int = MIRAGE_INPUT_SIZE
    ): PackedRgbaFrame {
        require(width > 0 && height > 0 && targetSize > 0) { "Invalid resize dimensions" }
        if (width == targetSize && height == targetSize) {
            return PackedRgbaFrame(src, width, height)
        }

        val side = min(width, height)
        val cropX0 = (width - side) / 2
        val cropY0 = (height - side) / 2
        val scale = if (targetSize == 1) 0.0 else (side - 1).toDouble() / (targetSize - 1).toDouble()
        val out = ByteArray(targetSize * targetSize * 4)

        for (dy in 0 until targetSize) {
            val sy = cropY0 + dy * scale
            val y0 = sy.toInt().coerceIn(0, height - 1)
            val y1 = (y0 + 1).coerceAtMost(height - 1)
            val fy = sy - y0
            val invFy = 1.0 - fy

            for (dx in 0 until targetSize) {
                val sx = cropX0 + dx * scale
                val x0 = sx.toInt().coerceIn(0, width - 1)
                val x1 = (x0 + 1).coerceAtMost(width - 1)
                val fx = sx - x0
                val invFx = 1.0 - fx

                val i00 = (y0 * width + x0) * 4
                val i10 = (y0 * width + x1) * 4
                val i01 = (y1 * width + x0) * 4
                val i11 = (y1 * width + x1) * 4
                val dstIdx = (dy * targetSize + dx) * 4

                for (c in 0..3) {
                    val v00 = src[i00 + c].toInt() and 0xFF
                    val v10 = src[i10 + c].toInt() and 0xFF
                    val v01 = src[i01 + c].toInt() and 0xFF
                    val v11 = src[i11 + c].toInt() and 0xFF
                    val top = v00 * invFx + v10 * fx
                    val bot = v01 * invFx + v11 * fx
                    out[dstIdx + c] = (top * invFy + bot * fy).toInt().coerceIn(0, 255).toByte()
                }
            }
        }
        return PackedRgbaFrame(out, targetSize, targetSize)
    }

    /**
     * Fast sampled mean brightness (0..255) so CameraX one-shot capture skips dark
     * auto-exposure startup frames before feeding Mirage.
     */
    fun estimateMeanLuma(rgba: ByteArray, width: Int, height: Int): Double {
        val pixels = width * height
        if (pixels <= 0 || rgba.size < pixels * 4) return 0.0
        val step = (pixels / 1024).coerceAtLeast(1)
        var sum = 0.0
        var count = 0
        var idx = 0
        while (idx < pixels) {
            val base = idx * 4
            val r = rgba[base].toInt() and 0xFF
            val g = rgba[base + 1].toInt() and 0xFF
            val b = rgba[base + 2].toInt() and 0xFF
            sum += 0.299 * r + 0.587 * g + 0.114 * b
            count++
            idx += step
        }
        return if (count == 0) 0.0 else sum / count
    }

    /**
     * Extracts a human-readable summary from raw `cactus_describe()` JSON output,
     * combining description/scene, object scores, and OCR text lines.
     */
    fun summarizeMirageJson(rawJson: String): String {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) return "Empty response from Mirage."

        // Mirage native engine can occasionally emit `-nan` / `nan` for detection scores.
        val sanitized = trimmed.replace(NAN_TOKEN_REGEX, ": null")
        val obj = MiniJson.parseObject(sanitized) ?: return trimmed
        if (obj["error_code"] != null || obj["ok"] == false || obj["success"] == false) {
            val code = obj["error_code"]?.toString() ?: "ERROR"
            val msg = obj["message"]?.toString() ?: trimmed
            return "$code: $msg"
        }

        val parts = mutableListOf<String>()
        val text = listOf("description", "scene", "summary", "caption", "result")
            .firstNotNullOfOrNull { key -> (obj[key] as? String)?.trim()?.takeIf { it.isNotEmpty() } }
        if (text != null) parts.add(text)

        val objects = (obj["objects"] ?: obj["detections"] ?: obj["items"]) as? List<*>
        if (!objects.isNullOrEmpty()) {
            val formatted = objects.mapNotNull { entry ->
                when (entry) {
                    is String -> entry.trim().takeIf { it.isNotEmpty() }
                    is Map<*, *> -> {
                        val label = (entry["label"] ?: entry["name"] ?: entry["entity"]
                            ?: entry["class"] ?: entry["category"])
                            ?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                        val score = (entry["score"] as? Number)?.toDouble()
                        if (score != null) {
                            "$label (${(score * 100.0).toInt()}%)"
                        } else {
                            label
                        }
                    }
                    else -> null
                }
            }.distinct().take(8)
            if (formatted.isNotEmpty()) {
                parts.add("Objects: ${formatted.joinToString(", ")}")
            }
        }

        val textField = obj["text"]
        when (textField) {
            is String -> textField.trim().takeIf { it.isNotEmpty() }?.let { parts.add("Text: $it") }
            is List<*> -> {
                val lines = textField.mapNotNull { entry ->
                    when (entry) {
                        is String -> entry.trim().takeIf { it.isNotEmpty() }
                        is Map<*, *> -> (entry["string"] ?: entry["text"] ?: entry["value"])
                            ?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                        else -> null
                    }
                }.distinct().take(5)
                if (lines.isNotEmpty()) parts.add("Text: ${lines.joinToString(" | ")}")
            }
        }

        return if (parts.isNotEmpty()) parts.joinToString("\n") else trimmed
    }

    private val NAN_TOKEN_REGEX = Regex(":\\s*-?(?:nan|NaN|inf|Infinity)\\b")
}
