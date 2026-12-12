package com.zynksoftware.documentscanner.common.utils

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/**
 * Smooths and validates mapped viewfinder quadrilaterals so the live document
 * frame stays responsive and steady even when pages fill the screen.
 */
internal class ViewfinderQuadTracker {
    data class TrackedQuad(val coords: FloatArray, val isStable: Boolean)

    private var smoothed: FloatArray? = null

    fun reset() {
        smoothed = null
    }

    fun update(rawCoords: FloatArray, viewWidth: Float, viewHeight: Float): TrackedQuad? {
        if (rawCoords.size != 8 || viewWidth <= 4f || viewHeight <= 4f) return null
        if (rawCoords.any { !it.isFinite() }) return null

        val marginX = viewWidth * MAX_OFFSCREEN_MARGIN
        val marginY = viewHeight * MAX_OFFSCREEN_MARGIN
        for (i in 0 until 4) {
            val x = rawCoords[i * 2]
            val y = rawCoords[i * 2 + 1]
            if (x < -marginX || x > viewWidth + marginX || y < -marginY || y > viewHeight + marginY) {
                return null
            }
        }

        val clamped = FloatArray(8) { i ->
            val maxBound = (if (i % 2 == 0) viewWidth else viewHeight) - EDGE_INSET
            rawCoords[i].coerceIn(EDGE_INSET, maxBound)
        }

        val viewArea = viewWidth.toDouble() * viewHeight.toDouble()
        val quadArea = polygonArea(clamped)
        if (quadArea < viewArea * MIN_VIEW_AREA_FRACTION) return null

        val prev = smoothed
        val diag = hypot(viewWidth.toDouble(), viewHeight.toDouble())
        if (prev == null) {
            smoothed = clamped.copyOf()
            return TrackedQuad(clamped, isStable = false)
        }

        val maxMove = maxCornerDistance(prev, clamped)
        val snapThreshold = diag * SNAP_MOVE_FRACTION
        val next = if (maxMove > snapThreshold) {
            clamped.copyOf()
        } else {
            FloatArray(8) { i -> prev[i] + SMOOTH_ALPHA * (clamped[i] - prev[i]) }
        }
        smoothed = next
        val isStable = maxMove <= diag * STABLE_MOVE_FRACTION &&
            quadArea >= viewArea * AUTO_CAPTURE_MIN_AREA_FRACTION &&
            quadArea <= viewArea * AUTO_CAPTURE_MAX_AREA_FRACTION
        return TrackedQuad(next.copyOf(), isStable = isStable)
    }

    companion object {
        private const val MAX_OFFSCREEN_MARGIN = 0.12f
        private const val EDGE_INSET = 2f
        private const val MIN_VIEW_AREA_FRACTION = 0.08
        private const val AUTO_CAPTURE_MIN_AREA_FRACTION = 0.14
        private const val AUTO_CAPTURE_MAX_AREA_FRACTION = 0.96
        private const val SMOOTH_ALPHA = 0.48f
        private const val SNAP_MOVE_FRACTION = 0.18
        private const val STABLE_MOVE_FRACTION = 0.025

        internal fun polygonArea(coords: FloatArray): Double {
            var sum = 0.0
            for (i in 0 until 4) {
                val x1 = coords[i * 2].toDouble()
                val y1 = coords[i * 2 + 1].toDouble()
                val j = (i + 1) % 4
                val x2 = coords[j * 2].toDouble()
                val y2 = coords[j * 2 + 1].toDouble()
                sum += x1 * y2 - x2 * y1
            }
            return abs(sum) / 2.0
        }

        internal fun maxCornerDistance(a: FloatArray, b: FloatArray): Double {
            var best = 0.0
            for (i in 0 until 4) {
                val d = hypot(
                    (a[i * 2] - b[i * 2]).toDouble(),
                    (a[i * 2 + 1] - b[i * 2 + 1]).toDouble(),
                )
                best = max(best, d)
            }
            return best
        }
    }
}
