package com.zynksoftware.documentscanner.common.utils

import org.opencv.core.Point

/** Decode each corner's largest confident region; never invent a missing corner. */
internal object DocumentHeatmap {
    private const val PRIMARY_THRESHOLD = 0.30f
    private const val FALLBACK_THRESHOLD = 0.18f
    private const val MAX_LOCALIZED_FRACTION = 0.15

    fun decode(heatmaps: Array<Array<FloatArray>>, width: Int, height: Int, rotation: Int): Array<Point>? {
        if (heatmaps.size != 4) return null
        val points = heatmaps.map { heat ->
            val rows = heat.size
            val cols = heat.firstOrNull()?.size ?: return null
            if (rows == 0 || cols == 0 || heat.any { it.size != cols }) return null
            val corner = findCorner(heat, rows, cols, PRIMARY_THRESHOLD, maxRegionCells = rows * cols)
                ?: findCorner(
                    heat,
                    rows,
                    cols,
                    FALLBACK_THRESHOLD,
                    maxRegionCells = (rows * cols * MAX_LOCALIZED_FRACTION).toInt().coerceAtLeast(4),
                )
                ?: return null
            toBuffer(corner.first, corner.second, width, height, rotation)
        }.toTypedArray()
        val ordered = DocumentCornerOrder.order(points) ?: return null
        val area = kotlin.math.abs(ordered.indices.sumOf { i ->
            val a = ordered[i]
            val b = ordered[(i + 1) % 4]
            a.x * b.y - a.y * b.x
        }) / 2 / (width.toDouble() * height)
        return ordered.takeIf { area in 0.08..0.98 }
    }

    private fun findCorner(
        heat: Array<FloatArray>,
        rows: Int,
        cols: Int,
        threshold: Float,
        maxRegionCells: Int,
    ): Pair<Double, Double>? {
        val visited = BooleanArray(rows * cols)
        val queue = IntArray(rows * cols)
        var bestCount = 0
        var bestWeight = 0.0
        var bestX = 0.0
        var bestY = 0.0
        for (y in 0 until rows) for (x in 0 until cols) {
            val start = y * cols + x
            if (visited[start] || !heat[y][x].isFinite() || heat[y][x] < threshold) continue
            var head = 0
            var tail = 1
            queue[0] = start
            visited[start] = true
            var sumX = 0.0
            var sumY = 0.0
            var sumWeight = 0.0
            while (head < tail) {
                val index = queue[head++]
                val px = index % cols
                val py = index / cols
                val w = heat[py][px].toDouble()
                sumX += (px + 0.5) * w
                sumY += (py + 0.5) * w
                sumWeight += w
                for (dy in -1..1) for (dx in -1..1) {
                    val nx = px + dx
                    val ny = py + dy
                    if (nx !in 0 until cols || ny !in 0 until rows) continue
                    val next = ny * cols + nx
                    if (!visited[next] && heat[ny][nx].isFinite() && heat[ny][nx] >= threshold) {
                        visited[next] = true
                        queue[tail++] = next
                    }
                }
            }
            if (tail <= maxRegionCells && (tail > bestCount || (tail == bestCount && sumWeight > bestWeight))) {
                bestCount = tail
                bestWeight = sumWeight
                bestX = sumX / sumWeight / cols
                bestY = sumY / sumWeight / rows
            }
        }
        return if (bestCount > 0 && bestWeight > 0.0) bestX to bestY else null
    }

    fun toBuffer(u: Double, v: Double, width: Int, height: Int, rotation: Int): Point = when (rotation) {
        90 -> Point(v * width, (1 - u) * height)
        180 -> Point((1 - u) * width, (1 - v) * height)
        270 -> Point((1 - v) * width, u * height)
        else -> Point(u * width, v * height)
    }

    /** Inverse of [toBuffer]: maps a camera-buffer point back to upright normalized [0, 1] coordinates. */
    fun fromBuffer(point: Point, width: Int, height: Int, rotation: Int): Point {
        val nx = (point.x / width.coerceAtLeast(1)).coerceIn(0.0, 1.0)
        val ny = (point.y / height.coerceAtLeast(1)).coerceIn(0.0, 1.0)
        return when (rotation) {
            90 -> Point(1.0 - ny, nx)
            180 -> Point(1.0 - nx, 1.0 - ny)
            270 -> Point(ny, 1.0 - nx)
            else -> Point(nx, ny)
        }
    }
}
