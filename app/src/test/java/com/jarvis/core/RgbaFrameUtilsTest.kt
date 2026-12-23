package com.jarvis.core

import com.jarvis.core.vision.RgbaFrameUtils
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class RgbaFrameUtilsTest {
    @Test
    fun stripsRowStridePaddingIntoTightRgbaBuffer() {
        // 2x2 image where each row has 2 extra padding bytes (rowStride = 10 instead of 8).
        val padded = byteArrayOf(
            1, 2, 3, 4,   5, 6, 7, 8,   99, 99,
            9, 10, 11, 12, 13, 14, 15, 16, 88, 88
        )
        val packed = RgbaFrameUtils.packRgbaTightly(
            src = padded,
            width = 2,
            height = 2,
            rowStride = 10,
            pixelStride = 4
        )
        assertArrayEquals(
            byteArrayOf(
                1, 2, 3, 4,   5, 6, 7, 8,
                9, 10, 11, 12, 13, 14, 15, 16
            ),
            packed
        )
    }

    @Test
    fun rotatesRgba90DegreesClockwiseAndSwapsDimensions() {
        // 2x1 image: [A, B] -> 90 CW becomes 1x2: [A] above [B]
        val src = byteArrayOf(
            10, 20, 30, 40,
            50, 60, 70, 80
        )
        val rotated = RgbaFrameUtils.rotateRgba(src, width = 2, height = 1, rotationDegrees = 90)
        assertEquals(1, rotated.width)
        assertEquals(2, rotated.height)
        assertArrayEquals(src, rotated.bytes)

        val rotated180 = RgbaFrameUtils.rotateRgba(src, width = 2, height = 1, rotationDegrees = 180)
        assertEquals(2, rotated180.width)
        assertEquals(1, rotated180.height)
        assertArrayEquals(
            byteArrayOf(
                50, 60, 70, 80,
                10, 20, 30, 40
            ),
            rotated180.bytes
        )
    }

    @Test
    fun summarizesMirageDescriptionObjectsAndErrors() {
        assertEquals(
            "A coffee mug on a wooden desk.",
            RgbaFrameUtils.summarizeMirageJson("""{"description":"A coffee mug on a wooden desk."}""")
        )
        assertEquals(
            "Objects: bottle (84%), phone\nText: OPEN",
            RgbaFrameUtils.summarizeMirageJson(
                """{"objects":[{"label":"bottle","score":0.84},{"name":"phone","score":-nan}],"text":[{"string":"OPEN"}]}"""
            )
        )
        assertEquals(
            "MODEL_NOT_LOADED: Import mirage.cact",
            RgbaFrameUtils.summarizeMirageJson("""{"ok":false,"error_code":"MODEL_NOT_LOADED","message":"Import mirage.cact"}""")
        )
    }

    @Test
    fun centerCropResizeProducesExpectedSquareBuffer() {
        // 4x2 uniform RGBA frame -> 2x2 square output
        val src = ByteArray(4 * 2 * 4) { 120.toByte() }
        val resized = RgbaFrameUtils.centerCropResizeSquareRgba(src, width = 4, height = 2, targetSize = 2)
        assertEquals(2, resized.width)
        assertEquals(2, resized.height)
        assertEquals(2 * 2 * 4, resized.bytes.size)
        assertEquals(120.toByte(), resized.bytes[0])
    }

    @Test
    fun estimatesMeanLumaAndHandlesExtendedMirageKeys() {
        val black = ByteArray(2 * 2 * 4) { 0 }
        val bright = ByteArray(2 * 2 * 4) { 200.toByte() }
        assertEquals(0.0, RgbaFrameUtils.estimateMeanLuma(black, 2, 2), 0.1)
        assertEquals(200.0, RgbaFrameUtils.estimateMeanLuma(bright, 2, 2), 0.5)

        assertEquals(
            "A person standing indoors.\nObjects: person (61%)",
            RgbaFrameUtils.summarizeMirageJson(
                """{"scene":"A person standing indoors.","detections":[{"entity":"person","score":0.61}]}"""
            )
        )
    }
}
