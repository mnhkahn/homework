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


package com.zynksoftware.documentscanner.ui.components

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.zynksoftware.documentscanner.R

internal class ScanCanvasView : FrameLayout {

    constructor(context: Context) : super(context)
    constructor(context: Context, attrs: AttributeSet?) : super(context, attrs)
    constructor(context: Context, attrs: AttributeSet?, defStyle: Int) : super(context, attrs, defStyle)

    companion object {
        private const val CLEAR_SHAPE_DELAY_IN_MILLIS = 600L
    }

    private var paint = Paint()
    private var border = Paint()
    private var cornerPaint = Paint()
    private val cornerRadiusPx = 5f * resources.displayMetrics.density
    private val path = Path()
    private val handlerClear = Handler(Looper.getMainLooper())
    private var hasShape = false

    private val colorDetectedBorder = Color.rgb(41, 182, 246)
    private val colorDetectedFill = Color.argb(38, 41, 182, 246)
    private val colorLockingBorder = Color.rgb(34, 197, 94)
    private val colorLockingFill = Color.argb(46, 34, 197, 94)

    private var pointer1: View = View(context)
    private var pointer2: View = View(context)
    private var pointer3: View = View(context)
    private var pointer4: View = View(context)

    init {
        paint.color = Color.argb(38, 41, 182, 246)
        paint.style = Paint.Style.FILL
        paint.isAntiAlias = true

        border.color = Color.rgb(41, 182, 246)
        border.strokeWidth = context.resources.getDimension(R.dimen.zdc_polygon_line_stroke_width) * 1.5f
        border.style = Paint.Style.STROKE
        border.strokeJoin = Paint.Join.ROUND
        border.strokeCap = Paint.Cap.ROUND
        border.isAntiAlias = true

        cornerPaint.color = Color.rgb(41, 182, 246)
        cornerPaint.style = Paint.Style.FILL
        cornerPaint.isAntiAlias = true

        pointer1.layoutParams = LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        pointer2.layoutParams = LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        pointer3.layoutParams = LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        pointer4.layoutParams = LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)

        clearPointersPosition()

        addView(pointer1)
        addView(pointer2)
        addView(pointer3)
        addView(pointer4)
    }

    private fun clearPointersPosition() {
        pointer1.x = 0F
        pointer1.y = 0F
        pointer2.x = 0F
        pointer2.y = 0F
        pointer3.x = 0F
        pointer3.y = 0F
        pointer4.x = 0F
        pointer4.y = 0F
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (!hasShape) return

        val saveCount = canvas.save()
        previewWidth?.let { pw ->
            previewHeight?.let { ph ->
                if (pw > 0f && ph > 0f) canvas.scale(width / pw, height / ph)
            }
        }

        path.reset()
        path.moveTo(pointer1.x, pointer1.y)
        path.lineTo(pointer2.x, pointer2.y)
        path.lineTo(pointer3.x, pointer3.y)
        path.lineTo(pointer4.x, pointer4.y)
        path.close()

        canvas.drawPath(path, paint)
        canvas.drawPath(path, border)
        canvas.drawCircle(pointer1.x, pointer1.y, cornerRadiusPx, cornerPaint)
        canvas.drawCircle(pointer2.x, pointer2.y, cornerRadiusPx, cornerPaint)
        canvas.drawCircle(pointer3.x, pointer3.y, cornerRadiusPx, cornerPaint)
        canvas.drawCircle(pointer4.x, pointer4.y, cornerRadiusPx, cornerPaint)
        canvas.restoreToCount(saveCount)
    }

    private var previewWidth: Float? = null
    private var previewHeight: Float? = null

    fun showMappedShape(points: FloatArray, locking: Boolean = false) {
        this.previewWidth = width.toFloat()
        this.previewHeight = height.toFloat()
        val pointer1x = points[0]
        val pointer1y = points[1]
        val pointer2x = points[2]
        val pointer2y = points[3]
        val pointer3x = points[4]
        val pointer3y = points[5]
        val pointer4x = points[6]
        val pointer4y = points[7]

        pointer1.x = pointer1x
        pointer1.y = pointer1y
        pointer2.x = pointer2x
        pointer2.y = pointer2y
        pointer3.x = pointer3x
        pointer3.y = pointer3y
        pointer4.x = pointer4x
        pointer4.y = pointer4y
        paint.color = if (locking) colorLockingFill else colorDetectedFill
        border.color = if (locking) colorLockingBorder else colorDetectedBorder
        cornerPaint.color = if (locking) colorLockingBorder else colorDetectedBorder
        hasShape = true

        handlerClear.removeCallbacks(runnable)
        invalidate()
    }

    fun displayedPoints(): FloatArray = floatArrayOf(
        pointer1.x, pointer1.y, pointer2.x, pointer2.y,
        pointer3.x, pointer3.y, pointer4.x, pointer4.y
    )

    fun clearShape() {
        handlerClear.removeCallbacks(runnable)
        handlerClear.postDelayed(runnable, CLEAR_SHAPE_DELAY_IN_MILLIS)
    }

    private val runnable = Runnable {
        hasShape = false
        pointer1.clearAnimation()
        pointer2.clearAnimation()
        pointer3.clearAnimation()
        pointer4.clearAnimation()
        clearPointersPosition()
        invalidate()
    }
}
