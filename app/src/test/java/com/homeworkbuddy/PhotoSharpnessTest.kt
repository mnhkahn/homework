package com.homeworkbuddy

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoSharpnessTest {
    @Test fun crispStrokesAreNotFlaggedAsBlurry() {
        val w = 120
        val h = 120
        val luma = ByteArray(w * h) { 250.toByte() }
        // Draw crisp 2px dark strokes on white paper.
        for (y in 20..100 step 12) {
            for (x in 20..100) {
                luma[y * w + x] = 40.toByte()
                luma[(y + 1) * w + x] = 40.toByte()
            }
        }
        assertFalse(PhotoSharpness.isLikelyBlurryLuma(luma, w, h))
    }

    @Test fun heavilyBlurredStrokesAreFlaggedAsBlurry() {
        val w = 120
        val h = 120
        val raw = DoubleArray(w * h) { 245.0 }
        for (y in 20..100 step 16) {
            for (x in 20..100) {
                raw[y * w + x] = 80.0
                raw[(y + 1) * w + x] = 80.0
            }
        }
        // Apply multi-pass box blur to simulate an out-of-focus photo.
        var cur = raw
        repeat(5) {
            val next = DoubleArray(w * h) { 245.0 }
            for (y in 2 until h - 2) {
                for (x in 2 until w - 2) {
                    var sum = 0.0
                    for (dy in -2..2) for (dx in -2..2) sum += cur[(y + dy) * w + (x + dx)]
                    next[y * w + x] = sum / 25.0
                }
            }
            cur = next
        }
        val luma = ByteArray(w * h) { cur[it].toInt().coerceIn(0, 255).toByte() }
        assertTrue(PhotoSharpness.isLikelyBlurryLuma(luma, w, h))
    }

    @Test fun blankPageDoesNotTriggerFalseBlurWarning() {
        val luma = ByteArray(100 * 100) { 252.toByte() }
        assertFalse(PhotoSharpness.isLikelyBlurryLuma(luma, 100, 100))
    }
}
