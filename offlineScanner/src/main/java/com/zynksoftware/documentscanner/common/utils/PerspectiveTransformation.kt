/**
    Copyright 2020 ZynkSoftware SRL

    Permission is hereby granted, free of charge, to any person obtaining a copy of this software and
    associated documentation files (the "Software"), to deal in the Software without restriction,
    including without limitation the rights to use, copy, modify, merge, publish, distribute,
    sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is
    furnished to do so, subject to the following conditions:

    The above copyright notice and this permission notice shall be included in all copies or
    substantial portions of the Software.

    THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED,
    INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
    NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM,
    DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
    OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
 */

package com.zynksoftware.documentscanner.common.utils

import com.zynksoftware.documentscanner.common.utils.MathUtils.getDistance
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.util.*

internal object PerspectiveTransformation {
    internal const val MAX_OUTPUT_EDGE = 3200.0

    fun transform(src: Mat, corners: MatOfPoint2f): Mat {
        val sortedCorners = sortCorners(corners)
        val size = getRectangleSize(sortedCorners)
        val result = Mat.zeros(size, src.type())
        val imageOutline = getOutline(result)
        val transformation = Imgproc.getPerspectiveTransform(sortedCorners, imageOutline)
        try {
            Imgproc.warpPerspective(src, result, transformation, size, Imgproc.INTER_CUBIC)
            return result
        } finally {
            sortedCorners.release()
            imageOutline.release()
            transformation.release()
        }
    }

    private fun getRectangleSize(rectangle: MatOfPoint2f): Size {
        val corners = rectangle.toArray()
        val top = getDistance(corners[0], corners[1])
        val right = getDistance(corners[1], corners[2])
        val bottom = getDistance(corners[2], corners[3])
        val left = getDistance(corners[3], corners[0])
        val (width, height) = outputDimensions(top, right, bottom, left)
        return Size(width, height)
    }

    internal fun outputDimensions(
        top: Double,
        right: Double,
        bottom: Double,
        left: Double,
        maxEdge: Double = MAX_OUTPUT_EDGE,
    ): Pair<Double, Double> {
        val rawWidth = maxOf(top, bottom).coerceAtLeast(1.0)
        val rawHeight = maxOf(right, left).coerceAtLeast(1.0)
        val longest = maxOf(rawWidth, rawHeight)
        val scale = if (longest > maxEdge) maxEdge / longest else 1.0
        return (rawWidth * scale).coerceAtLeast(1.0) to (rawHeight * scale).coerceAtLeast(1.0)
    }

    private fun getOutline(image: Mat): MatOfPoint2f {
        val topLeft = Point(0.toDouble(), 0.toDouble())
        val topRight = Point(image.cols().toDouble(), 0.toDouble())
        val bottomRight = Point(image.cols().toDouble(), image.rows().toDouble())
        val bottomLeft = Point(0.toDouble(), image.rows().toDouble())
        val points = arrayOf(topLeft, topRight, bottomRight, bottomLeft)
        val result = MatOfPoint2f()
        result.fromArray(*points)
        return result
    }

    private fun sortCorners(corners: MatOfPoint2f): MatOfPoint2f {
        val sorted = DocumentCornerOrder.order(corners.toArray()) ?: error("Invalid document corners")
        return MatOfPoint2f(*sorted)
    }
}
