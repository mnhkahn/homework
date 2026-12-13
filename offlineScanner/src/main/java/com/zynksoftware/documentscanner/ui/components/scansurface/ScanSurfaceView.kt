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


package com.zynksoftware.documentscanner.ui.components.scansurface

import android.content.Context
import android.media.MediaActionSound
import android.os.CountDownTimer
import android.util.AttributeSet
import android.util.Log
import android.view.LayoutInflater
import android.view.MotionEvent
import android.widget.FrameLayout
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.camera.view.transform.CoordinateTransform
import android.os.SystemClock
import android.widget.Toast
import androidx.camera.view.transform.ImageProxyTransformFactory
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.zynksoftware.documentscanner.R
import com.zynksoftware.documentscanner.common.utils.DocumentHeatmap
import com.zynksoftware.documentscanner.common.utils.NeuralDocumentDetector
import com.zynksoftware.documentscanner.common.utils.ViewfinderQuadTracker
import com.zynksoftware.documentscanner.model.DocumentScannerErrorModel
import com.zynksoftware.documentscanner.model.DocumentScannerErrorModel.ErrorMessage
import kotlinx.android.synthetic.main.scan_surface_view.view.*
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

internal class ScanSurfaceView : FrameLayout {

    companion object {
        private val TAG = ScanSurfaceView::class.simpleName

        private const val TIME_POST_PICTURE = 1500L
        private const val AUTO_CAPTURE_HOLD_MS = 900L
        private const val PROACTIVE_FOCUS_INTERVAL_MS = 2500L
        private const val PREVIEW_QUAD_MAX_AGE_MS = 1500L
        private const val ANALYSIS_THROTTLE_MS = 90L
        private const val MISSED_FRAME_GRACE_MS = 450L
        private const val IMAGE_ANALYSIS_SCALE_WIDTH = 800
        private val analysisExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    }

    constructor(context: Context) : super(context)
    constructor(context: Context, attrs: AttributeSet?) : super(context, attrs)
    constructor(context: Context, attrs: AttributeSet?, defStyle: Int) : super(context, attrs, defStyle)

    lateinit var lifecycleOwner: LifecycleOwner
    lateinit var listener: ScanSurfaceListener
    lateinit var originalImageFile: File

    private var autoCaptureTimer: CountDownTimer? = null
    private val shutterSound = MediaActionSound()
    private var millisLeft = 0L
    private var isAutoCaptureScheduled = false
    @Volatile private var isCapturing = false
    private var lastValidFrameAt = 0L
    private var lastAnalyzedAt = 0L
    private var lastAutoFocusAt = 0L
    private var lastHintState: ScanHintState = ScanHintState.SEARCHING
    private val quadTracker = ViewfinderQuadTracker()
    @Volatile private var lastLockedNormalizedQuad: Array<Point>? = null
    @Volatile private var lastLockedQuadAt: Long = 0L
    @Volatile private var pendingCapturePreviewQuad: Array<Point>? = null

    private var imageAnalysis: ImageAnalysis? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private lateinit var previewSize: android.util.Size

    var isAutoCaptureOn: Boolean = true
    private var isFlashEnabled: Boolean = false
    private var flashMode: Int = ImageCapture.FLASH_MODE_OFF

    init {
        LayoutInflater.from(context).inflate(R.layout.scan_surface_view, this, true)
        setupTapToFocus()
    }

    private fun setupTapToFocus() {
        viewFinder.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_UP) {
                focusAt(event.x, event.y)
            }
            true
        }
    }

    private fun focusAt(x: Float, y: Float) {
        val control = camera?.cameraControl ?: return
        if (viewFinder.width <= 0 || viewFinder.height <= 0) return
        val point = viewFinder.meteringPointFactory.createPoint(x, y)
        val action = FocusMeteringAction.Builder(
            point,
            FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE,
        ).setAutoCancelDuration(3, TimeUnit.SECONDS).build()
        control.startFocusAndMetering(action)
    }

    fun start() {
        viewFinder.post {
            viewFinder.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
            previewSize = android.util.Size(viewFinder.width, viewFinder.height)
            openCamera()
        }
    }

    private fun clearAndInvalidateCanvas() {
        scanCanvasView.clearShape()
    }

    private fun openCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)

        cameraProviderFuture.addListener({
            cameraProvider = cameraProviderFuture.get()

            try {
                bindCamera()
                checkIfFlashIsPresent()
            } catch (exc: Exception) {
                Log.e(TAG, ErrorMessage.CAMERA_USE_CASE_BINDING_FAILED.error, exc)
                listener.onError(DocumentScannerErrorModel(ErrorMessage.CAMERA_USE_CASE_BINDING_FAILED, exc))
            }
        }, ContextCompat.getMainExecutor(context))
    }

    private fun bindCamera() {
        cameraProvider?.unbindAll()
        camera = null
        setUseCases()
    }

    private fun setImageCapture(displayRotation: Int) {
        if(imageCapture != null && cameraProvider?.isBound(imageCapture!!) == true) {
            cameraProvider?.unbind(imageCapture)
        }

        imageCapture = null
        imageCapture = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .setJpegQuality(95)
            .setTargetRotation(displayRotation)
            .setFlashMode(flashMode)
            .build()
    }

    fun unbindCamera() {
        cameraProvider?.unbind(imageAnalysis)
        clearLastFrame()
    }

    private fun clearLastFrame() {
        lastValidFrameAt = 0L
        quadTracker.reset()
        updateHintState(ScanHintState.SEARCHING)
    }

    private fun updateHintState(state: ScanHintState) {
        if (lastHintState != state && ::listener.isInitialized) {
            lastHintState = state
            listener.onScanHintChanged(state)
        }
    }

    fun consumePendingPreviewQuad(): Array<Point>? {
        val quad = pendingCapturePreviewQuad
        pendingCapturePreviewQuad = null
        return quad
    }

    private fun setUseCases() {
        val displayRotation = viewFinder.display?.rotation ?: return
        viewFinder.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        val preview = Preview.Builder()
            .setTargetRotation(displayRotation)
            .setTargetResolution(previewSize)
            .build()
            .also {
                it.setSurfaceProvider(viewFinder.surfaceProvider)
            }

        setImageCapture(displayRotation)

        val aspectRatio: Float = previewSize.width / previewSize.height.toFloat()
        val width = IMAGE_ANALYSIS_SCALE_WIDTH
        val height = (width / aspectRatio).roundToInt()

        imageAnalysis = ImageAnalysis.Builder()
            .setTargetRotation(displayRotation)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setTargetResolution(android.util.Size(width, height))
            .build()

        imageAnalysis?.setAnalyzer(analysisExecutor) { image ->
            var pendingQuad: com.zynksoftware.documentscanner.ui.components.Quadrilateral? = null
            try {
                val now = SystemClock.elapsedRealtime()
                if (isCapturing || now - lastAnalyzedAt < ANALYSIS_THROTTLE_MS) return@setAnalyzer
                lastAnalyzedAt = now
                val frameSize = Size(image.width.toDouble(), image.height.toDouble())
                val rotationDegrees = image.imageInfo.rotationDegrees
                val quad = NeuralDocumentDetector.detect(context.applicationContext, image)
                pendingQuad = quad
                val source = ImageProxyTransformFactory().getOutputTransform(image)
                ContextCompat.getMainExecutor(context).execute {
                    try {
                        if (!isCapturing && isAttachedToWindow) {
                            if (quad == null || !drawLargestRect(quad.contour, quad.points, frameSize, rotationDegrees, source)) {
                                cancelAutoCapture()
                                // Tolerate brief missed frames without flashing the border.
                                if (SystemClock.elapsedRealtime() - lastValidFrameAt > MISSED_FRAME_GRACE_MS) {
                                    clearLastFrame()
                                    clearAndInvalidateCanvas()
                                }
                            }
                        }
                    } finally {
                        quad?.contour?.release()
                    }
                }
                pendingQuad = null
            } catch (e: Exception) {
                Log.e(TAG, ErrorMessage.DETECT_LARGEST_QUADRILATERAL_FAILED.error, e)
                ContextCompat.getMainExecutor(context).execute {
                    if (!isCapturing) {
                        clearLastFrame()
                        cancelAutoCapture()
                        clearAndInvalidateCanvas()
                    }
                }
            } finally {
                pendingQuad?.contour?.release()
                image.close()
            }
        }

        val group = UseCaseGroup.Builder().addUseCase(preview).addUseCase(imageAnalysis!!).addUseCase(imageCapture!!)
        viewFinder.viewPort?.let { group.setViewPort(it) }
        camera = cameraProvider!!.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, group.build())
    }

    private fun drawLargestRect(
        approx: MatOfPoint2f,
        points: Array<Point>,
        stdSize: Size,
        rotationDegrees: Int,
        source: androidx.camera.view.transform.OutputTransform,
    ): Boolean {
        // Convert camera-buffer coordinates to the actual PreviewView, including
        // rotation and center crop. A desktop-like landscape tablet cannot use
        // the original hard-coded portrait rotation.
        val target = viewFinder.outputTransform
        val area = kotlin.math.abs(org.opencv.imgproc.Imgproc.contourArea(approx))
        val imageArea = stdSize.width * stdSize.height
        if (target == null || area < imageArea * 0.08 || area > imageArea * 0.98 || com.zynksoftware.documentscanner.common.utils.DocumentCornerOrder.order(points) == null) {
            return false
        }
        val coords = FloatArray(8) { i -> if (i % 2 == 0) points[i / 2].x.toFloat() else points[i / 2].y.toFloat() }
        CoordinateTransform(source, target).mapPoints(coords)
        val tracked = quadTracker.update(coords, viewFinder.width.toFloat(), viewFinder.height.toFloat()) ?: return false

        val now = SystemClock.elapsedRealtime()
        val wasSearching = lastValidFrameAt == 0L
        lastValidFrameAt = now
        lastLockedNormalizedQuad = Array(4) { i ->
            DocumentHeatmap.fromBuffer(points[i], stdSize.width.toInt(), stdSize.height.toInt(), rotationDegrees)
        }
        lastLockedQuadAt = now

        // Focus proactively while the user is framing the page so pressing the
        // shutter (or triggering auto-capture) snaps immediately without lag.
        if (wasSearching || now - lastAutoFocusAt >= PROACTIVE_FOCUS_INTERVAL_MS) {
            lastAutoFocusAt = now
            val cx = (tracked.coords[0] + tracked.coords[2] + tracked.coords[4] + tracked.coords[6]) / 4f
            val cy = (tracked.coords[1] + tracked.coords[3] + tracked.coords[5] + tracked.coords[7]) / 4f
            focusAt(cx, cy)
        }

        if (isAutoCaptureOn && tracked.isStable) {
            if (!isAutoCaptureScheduled) scheduleAutoCapture()
            scanCanvasView.showMappedShape(tracked.coords, locking = true)
            updateHintState(ScanHintState.AUTO_CAPTURING)
        } else {
            cancelAutoCapture()
            scanCanvasView.showMappedShape(tracked.coords, locking = false)
            updateHintState(if (isAutoCaptureOn) ScanHintState.DETECTED_AUTO else ScanHintState.DETECTED_MANUAL)
        }
        return true
    }

    private fun scheduleAutoCapture() {
        isAutoCaptureScheduled = true
        shutterSound.play(MediaActionSound.SHUTTER_CLICK)
        millisLeft = 0L
        autoCaptureTimer = object : CountDownTimer(AUTO_CAPTURE_HOLD_MS, 100) {
            override fun onTick(millisUntilFinished: Long) {
                if (millisUntilFinished != millisLeft) {
                    millisLeft = millisUntilFinished
                }
            }

            override fun onFinish() {
                isAutoCaptureScheduled = false
                autoCapture()
            }
        }
        autoCaptureTimer?.start()
    }

    private fun autoCapture() {
        if (isCapturing)
            return
        cancelAutoCapture()
        takePicture()
    }

    fun takePicture() {
        if (isCapturing) return
        val displayRotation = viewFinder.display?.rotation ?: return
        val imageCapture = imageCapture ?: return
        // Detection only enables automatic cropping; manual capture must always work.
        cancelAutoCapture()
        Log.d(TAG, "ZDCtakePicture Starts ${System.currentTimeMillis()}")
        listener.scanSurfaceShowProgress()
        isCapturing = true

        // Snapshot the last locked preview quad so capture can fall back to it
        // if the final full-res shot misses a low-contrast edge.
        pendingCapturePreviewQuad = if (SystemClock.elapsedRealtime() - lastLockedQuadAt <= PREVIEW_QUAD_MAX_AGE_MS) {
            lastLockedNormalizedQuad
        } else null

        // PreviewView follows the display even if the preview use case was bound earlier.
        // Fire immediately (focus already ran proactively during framing) to avoid hand shake.
        imageCapture.targetRotation = displayRotation
        val outputOptions = ImageCapture.OutputFileOptions.Builder(originalImageFile).build()
        imageCapture.takePicture(outputOptions, ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onError(exc: ImageCaptureException) {
                    listener.scanSurfaceHideProgress()
                    isCapturing = false
                    Log.e(TAG, "${ErrorMessage.PHOTO_CAPTURE_FAILED.error}: ${exc.message}", exc)
                    listener.onError(DocumentScannerErrorModel(ErrorMessage.PHOTO_CAPTURE_FAILED, exc))
                }

                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    try {
                        unbindCamera()
                        clearAndInvalidateCanvas()
                        listener.scanSurfacePictureTaken()
                    } catch (e: Exception) {
                        listener.scanSurfaceHideProgress()
                        isCapturing = false
                        Log.e(TAG, "Unable to process captured image", e)
                        Toast.makeText(context, R.string.zdc_photo_process_retry, Toast.LENGTH_LONG).show()
                    }
                    postDelayed({ isCapturing = false }, TIME_POST_PICTURE)
                    Log.d(TAG, "ZDCtakePicture ends ${System.currentTimeMillis()}")
                }
            })
    }

    private fun checkIfFlashIsPresent() {
        if (camera?.cameraInfo?.hasFlashUnit() == true) {
            listener.showFlash()
        } else {
            listener.hideFlash()
        }
    }

    private fun cancelAutoCapture() {
        if (isAutoCaptureScheduled) {
            isAutoCaptureScheduled = false
            autoCaptureTimer?.cancel()
        }
    }

    fun switchFlashState() {
        isFlashEnabled = !isFlashEnabled
        flashMode = if (isFlashEnabled) {
            listener.showFlashModeOn()
            ImageCapture.FLASH_MODE_ON
        } else {
            listener.showFlashModeOff()
            ImageCapture.FLASH_MODE_OFF
        }
        imageCapture?.flashMode = flashMode
    }
}
