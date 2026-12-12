package com.zynksoftware.documentscanner.common.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewfinderQuadTrackerTest {
    @Test fun acceptsAndClampsCornersSlightlyOutsideViewport() {
        val tracker = ViewfinderQuadTracker()
        val coords = floatArrayOf(
            -40f, -30f,
            1030f, -20f,
            1020f, 820f,
            -25f, 830f,
        )
        val tracked = tracker.update(coords, 1000f, 800f)
        assertNotNull(tracked)
        assertEquals(2f, tracked!!.coords[0], 0.01f)
        assertEquals(2f, tracked.coords[1], 0.01f)
        assertEquals(998f, tracked.coords[2], 0.01f)
        assertEquals(798f, tracked.coords[5], 0.01f)
    }

    @Test fun rejectsQuadFarOutsideViewport() {
        val tracker = ViewfinderQuadTracker()
        val coords = floatArrayOf(
            -250f, 100f,
            800f, 100f,
            800f, 700f,
            100f, 700f,
        )
        assertNull(tracker.update(coords, 1000f, 800f))
    }

    @Test fun smoothsSmallJitterAndReportsStability() {
        val tracker = ViewfinderQuadTracker()
        val first = floatArrayOf(100f, 100f, 900f, 100f, 900f, 700f, 100f, 700f)
        val t1 = requireNotNull(tracker.update(first, 1000f, 800f))
        assertFalse(t1.isStable)

        val jittered = floatArrayOf(110f, 106f, 908f, 104f, 895f, 705f, 104f, 696f)
        val t2 = requireNotNull(tracker.update(jittered, 1000f, 800f))
        assertTrue(t2.isStable)
        assertTrue("expected smoothed x between 100 and 110, got ${t2.coords[0]}", t2.coords[0] in 103f..107f)
    }

    @Test fun snapsImmediatelyOnLargePageMovement() {
        val tracker = ViewfinderQuadTracker()
        val first = floatArrayOf(100f, 100f, 500f, 100f, 500f, 500f, 100f, 500f)
        assertNotNull(tracker.update(first, 1000f, 800f))

        val moved = floatArrayOf(450f, 200f, 900f, 200f, 900f, 700f, 450f, 700f)
        val t2 = requireNotNull(tracker.update(moved, 1000f, 800f))
        assertFalse(t2.isStable)
        assertEquals(450f, t2.coords[0], 0.01f)
    }
}
