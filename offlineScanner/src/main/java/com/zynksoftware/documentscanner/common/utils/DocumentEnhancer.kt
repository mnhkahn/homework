package com.zynksoftware.documentscanner.common.utils

import android.graphics.Bitmap
import com.zynksoftware.documentscanner.common.extensions.toBitmap
import com.zynksoftware.documentscanner.common.extensions.toMat
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Enhances scanned homework pages so faint graphite pencil strokes become dark
 * and crisp while removing uneven desk-lamp lighting, shadows, and yellow paper
 * cast, without washing out red teacher markings or textbook illustrations.
 */
internal object DocumentEnhancer {
    private const val ILLUMINATION_WORK_MAX_DIM = 240.0
    private const val ILLUMINATION_CLOSE_KERNEL = 13.0
    private const val ILLUMINATION_BLUR_KERNEL = 15.0
    private const val PAPER_MASK_THRESHOLD = 235.0
    private const val MIN_PAPER_PIXELS = 50
    private const val COLOR_CAST_CORRECTION = 0.85

    internal const val VALLEY_NOISE_FLOOR = 9
    internal const val VALLEY_BOOST_GAIN = 1.65
    internal const val VALLEY_BOOST_MAX = 140
    internal const val TONE_BLACK_POINT = 18.0
    internal const val TONE_WHITE_POINT = 244.0
    internal const val TONE_GAMMA = 2.15
    private const val UNSHARP_AMOUNT = 0.35

    private val valleyBoostTable: ByteArray by lazy { buildValleyBoostLut() }
    private val toneCurveTable: ByteArray by lazy { buildToneCurveLut() }

    fun enhance(bitmap: Bitmap): Bitmap {
        if (bitmap.width <= 0 || bitmap.height <= 0) return bitmap
        val rgba = bitmap.toMat()
        try {
            enhanceRgbaInPlace(rgba)
            return rgba.toBitmap()
        } finally {
            rgba.release()
        }
    }

    fun enhanceRgbaInPlace(rgba: Mat) {
        val w = rgba.cols()
        val h = rgba.rows()
        if (w <= 0 || h <= 0) return

        val rgb = Mat()
        val lab = Mat()
        val channels = ArrayList<Mat>(3)
        val smallL = Mat()
        val kernel = Imgproc.getStructuringElement(
            Imgproc.MORPH_ELLIPSE,
            Size(ILLUMINATION_CLOSE_KERNEL, ILLUMINATION_CLOSE_KERNEL),
        )
        val bgSmall = Mat()
        val bg = Mat()
        val normL = Mat()
        val smallNorm = Mat()
        val smallA = Mat()
        val smallB = Mat()
        val paperMask = Mat()
        val localRef = Mat()
        val valley = Mat()
        val valleyBoostLut = Mat(1, 256, CvType.CV_8UC1)
        val valleyBoost = Mat()
        val boostedL = Mat()
        val toneCurveLut = Mat(1, 256, CvType.CV_8UC1)
        val enhL = Mat()
        val blurred = Mat()
        val mergedLab = Mat()
        val outRgb = Mat()

        try {
            if (rgba.channels() == 4) {
                Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
            } else {
                rgba.copyTo(rgb)
            }
            Imgproc.cvtColor(rgb, lab, Imgproc.COLOR_RGB2Lab)
            Core.split(lab, channels)
            val lChan = channels[0]
            val aChan = channels[1]
            val bChan = channels[2]

            // 1. Estimate local paper illumination on a downscaled L plane.
            val maxDim = max(w, h)
            val (sw, sh) = illuminationWorkSize(w, h)
            val smallSize = Size(sw.toDouble(), sh.toDouble())
            val fullSize = Size(w.toDouble(), h.toDouble())

            Imgproc.resize(lChan, smallL, smallSize, 0.0, 0.0, Imgproc.INTER_AREA)
            Imgproc.morphologyEx(smallL, bgSmall, Imgproc.MORPH_CLOSE, kernel)
            Imgproc.GaussianBlur(
                bgSmall,
                bgSmall,
                Size(ILLUMINATION_BLUR_KERNEL, ILLUMINATION_BLUR_KERNEL),
                0.0,
            )
            Imgproc.resize(bgSmall, bg, fullSize, 0.0, 0.0, Imgproc.INTER_LINEAR)
            Core.max(bg, Scalar(1.0), bg)

            // 2. Normalize luminance against local paper brightness.
            Core.divide(lChan, bg, normL, 255.0)

            // 3. Neutralize yellow paper / warm lamp cast while preserving red/blue markings.
            Imgproc.resize(normL, smallNorm, smallSize, 0.0, 0.0, Imgproc.INTER_AREA)
            Imgproc.resize(aChan, smallA, smallSize, 0.0, 0.0, Imgproc.INTER_AREA)
            Imgproc.resize(bChan, smallB, smallSize, 0.0, 0.0, Imgproc.INTER_AREA)
            Core.compare(smallNorm, Scalar(PAPER_MASK_THRESHOLD), paperMask, Core.CMP_GE)
            if (Core.countNonZero(paperMask) > MIN_PAPER_PIXELS) {
                val aShift = (Core.mean(smallA, paperMask).`val`[0] - 128.0) * COLOR_CAST_CORRECTION
                val bShift = (Core.mean(smallB, paperMask).`val`[0] - 128.0) * COLOR_CAST_CORRECTION
                aChan.convertTo(aChan, CvType.CV_8UC1, 1.0, -aShift)
                bChan.convertTo(bChan, CvType.CV_8UC1, 1.0, -bShift)
            }

            // 4. Noise-gated local stroke darkening for faint pencil handwriting.
            val sigmaLocal = localReferenceSigma(maxDim)
            Imgproc.GaussianBlur(normL, localRef, Size(0.0, 0.0), sigmaLocal)
            Core.subtract(localRef, normL, valley)
            valleyBoostLut.put(0, 0, valleyBoostTable)
            Core.LUT(valley, valleyBoostLut, valleyBoost)
            Core.subtract(normL, valleyBoost, boostedL)

            // 5. Pencil-friendly tone curve + gentle luminance-only unsharp mask.
            toneCurveLut.put(0, 0, toneCurveTable)
            Core.LUT(boostedL, toneCurveLut, enhL)
            Imgproc.GaussianBlur(enhL, blurred, Size(0.0, 0.0), 1.1)
            Core.addWeighted(enhL, 1.0 + UNSHARP_AMOUNT, blurred, -UNSHARP_AMOUNT, 0.0, enhL)

            Core.merge(listOf(enhL, aChan, bChan), mergedLab)
            Imgproc.cvtColor(mergedLab, outRgb, Imgproc.COLOR_Lab2RGB)
            if (rgba.channels() == 4) {
                Imgproc.cvtColor(outRgb, rgba, Imgproc.COLOR_RGB2RGBA)
            } else {
                outRgb.copyTo(rgba)
            }
        } finally {
            rgb.release()
            lab.release()
            channels.forEach { it.release() }
            smallL.release()
            kernel.release()
            bgSmall.release()
            bg.release()
            normL.release()
            smallNorm.release()
            smallA.release()
            smallB.release()
            paperMask.release()
            localRef.release()
            valley.release()
            valleyBoostLut.release()
            valleyBoost.release()
            boostedL.release()
            toneCurveLut.release()
            enhL.release()
            blurred.release()
            mergedLab.release()
            outRgb.release()
        }
    }

    internal fun illuminationWorkSize(width: Int, height: Int): Pair<Int, Int> {
        val maxDim = max(width, height).coerceAtLeast(1)
        val scale = min(1.0, ILLUMINATION_WORK_MAX_DIM / maxDim)
        val sw = max(16, (width * scale).roundToInt())
        val sh = max(16, (height * scale).roundToInt())
        return sw to sh
    }

    internal fun localReferenceSigma(maxDim: Int): Double =
        (maxDim * 0.006).coerceIn(4.0, 14.0)

    internal fun buildValleyBoostLut(
        noiseFloor: Int = VALLEY_NOISE_FLOOR,
        gain: Double = VALLEY_BOOST_GAIN,
        maxBoost: Int = VALLEY_BOOST_MAX,
    ): ByteArray = ByteArray(256) { v ->
        val value = if (v <= noiseFloor) 0
        else ((v - noiseFloor) * gain).roundToInt().coerceIn(0, maxBoost)
        value.toByte()
    }

    internal fun buildToneCurveLut(
        blackPoint: Double = TONE_BLACK_POINT,
        whitePoint: Double = TONE_WHITE_POINT,
        gamma: Double = TONE_GAMMA,
    ): ByteArray {
        val span = (whitePoint - blackPoint).coerceAtLeast(1.0)
        return ByteArray(256) { x ->
            val t = ((x - blackPoint) / span).coerceIn(0.0, 1.0)
            (t.pow(gamma) * 255.0).roundToInt().coerceIn(0, 255).toByte()
        }
    }
}
