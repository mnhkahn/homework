package com.zynksoftware.documentscanner.common.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentEnhancerTest {
    @Test fun valleyBoostIgnoresPaperGrainAndBoostsFaintPencil() {
        val lut = DocumentEnhancer.buildValleyBoostLut()
        for (v in 0..DocumentEnhancer.VALLEY_NOISE_FLOOR) {
            assertEquals("grain at $v should not be boosted", 0, lut[v].toInt() and 0xFF)
        }
        val faintPencilBoost = lut[25].toInt() and 0xFF
        assertTrue("faint pencil valley=25 should receive meaningful boost, got $faintPencilBoost", faintPencilBoost in 20..40)
        assertEquals(DocumentEnhancer.VALLEY_BOOST_MAX, lut[255].toInt() and 0xFF)
    }

    @Test fun toneCurveWhitensPaperAndDarkensPencilMidtones() {
        val lut = DocumentEnhancer.buildToneCurveLut()
        assertEquals(0, lut[0].toInt() and 0xFF)
        assertEquals(0, lut[18].toInt() and 0xFF)
        assertEquals(255, lut[244].toInt() and 0xFF)
        assertEquals(255, lut[255].toInt() and 0xFF)

        val faintPencilOut = lut[200].toInt() and 0xFF
        assertTrue("faint pencil 200 should darken noticeably, got $faintPencilOut", faintPencilOut < 170)
        val mediumPencilOut = lut[160].toInt() and 0xFF
        assertTrue("medium pencil 160 should darken strongly, got $mediumPencilOut", mediumPencilOut < 105)
    }

    @Test fun illuminationWorkSizePreservesAspectRatioAndBoundsMaxEdge() {
        val (w, h) = DocumentEnhancer.illuminationWorkSize(1200, 1800)
        assertEquals(160, w)
        assertEquals(240, h)
    }

    @Test fun perspectiveOutputDimensionsPreferMaxEdgeAndRespectCap() {
        val (w, h) = PerspectiveTransformation.outputDimensions(
            top = 1200.0,
            right = 2000.0,
            bottom = 1600.0,
            left = 1800.0,
        )
        assertEquals(1600.0, w, 0.01)
        assertEquals(2000.0, h, 0.01)

        val (cappedW, cappedH) = PerspectiveTransformation.outputDimensions(
            top = 3000.0,
            right = 4000.0,
            bottom = 3000.0,
            left = 4000.0,
            maxEdge = 3200.0,
        )
        assertEquals(2400.0, cappedW, 0.01)
        assertEquals(3200.0, cappedH, 0.01)
    }
}
