package com.homeworkbuddy

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/** Only unsubmitted photos owned by this app may be removed during review. */
internal fun deletePendingHomeworkPhoto(context: Context, uri: Uri) {
    if (uri.authority == "${context.packageName}.fileprovider" &&
        uri.path?.startsWith("/homework_photos/") == true) {
        runCatching { context.contentResolver.delete(uri, null, null) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun HomeworkPhotoPreviewDialog(
    photos: List<Uri>,
    initialPage: Int,
    maxPhotos: Int,
    submitting: Boolean,
    onRetakePhoto: (Int) -> Unit,
    onRemovePhoto: (Int) -> Unit,
    onAddPhoto: () -> Unit,
    onSubmit: () -> Unit,
    onCancel: () -> Unit,
) {
    if (photos.isEmpty()) return
    val pager = rememberPagerState(initialPage = initialPage.coerceIn(photos.indices), pageCount = { photos.size })
    val scope = rememberCoroutineScope()
    val current = photos.getOrNull(pager.currentPage)
    var scale by remember(current) { mutableFloatStateOf(1f) }
    var offset by remember(current) { mutableStateOf(Offset.Zero) }
    var readyPhotos by remember { mutableStateOf<Set<Uri>>(emptySet()) }
    var blurryPhotos by remember { mutableStateOf<Set<Uri>>(emptySet()) }
    val transform = rememberTransformableState { zoom, pan, _ ->
        scale = (scale * zoom).coerceIn(1f, 6f)
        offset = if (scale == 1f) Offset.Zero else offset + pan
    }
    LaunchedEffect(photos.size) {
        if (pager.currentPage > photos.lastIndex) pager.scrollToPage(photos.lastIndex)
    }
    Dialog(
        onDismissRequest = { if (!submitting) onCancel() },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize().systemBarsPadding()
                .padding(start = 12.dp, top = 12.dp, end = 12.dp, bottom = 80.dp),
            shape = RoundedCornerShape(24.dp),
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.photo_preview_title), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = onCancel, enabled = !submitting) { Text(stringResource(R.string.photo_preview_cancel_submit)) }
                }
                Text(stringResource(R.string.photo_preview_hint))
                if (current != null && current in blurryPhotos) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = stringResource(R.string.photo_preview_blurry_warning),
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                }
                HorizontalPager(
                    state = pager,
                    key = { photos[it] },
                    modifier = Modifier.weight(1f).fillMaxWidth().clip(RectangleShape),
                    userScrollEnabled = scale <= 1f,
                ) { page ->
                    val uri = photos[page]
                    PendingPhotoPreview(
                        uri = uri,
                        description = stringResource(R.string.photo_preview_image_desc, page + 1),
                        imageModifier = Modifier.fillMaxSize()
                            .transformable(transform, canPan = { scale > 1f }, enabled = page == pager.currentPage)
                            .graphicsLayer {
                                scaleX = if (page == pager.currentPage) scale else 1f
                                scaleY = scaleX
                                translationX = if (page == pager.currentPage) offset.x else 0f
                                translationY = if (page == pager.currentPage) offset.y else 0f
                            },
                        onReady = { ready, blurry ->
                            readyPhotos = if (ready) readyPhotos + uri else readyPhotos - uri
                            blurryPhotos = if (ready && blurry) blurryPhotos + uri else blurryPhotos - uri
                        },
                    )
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(
                        onClick = { scope.launch { pager.scrollToPage(pager.currentPage - 1) } },
                        enabled = pager.currentPage > 0 && !pager.isScrollInProgress,
                    ) { Text(stringResource(R.string.photo_preview_prev)) }
                    Text(stringResource(R.string.photo_preview_counter, (pager.currentPage + 1).coerceAtMost(photos.size), photos.size))
                    TextButton(onClick = { scale = 1f; offset = Offset.Zero }, enabled = scale > 1f) { Text(stringResource(R.string.photo_preview_reset_zoom)) }
                    TextButton(
                        onClick = { scope.launch { pager.scrollToPage(pager.currentPage + 1) } },
                        enabled = pager.currentPage < photos.lastIndex && !pager.isScrollInProgress,
                    ) { Text(stringResource(R.string.photo_preview_next)) }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { onRetakePhoto(pager.currentPage) },
                        enabled = !submitting && current != null && !pager.isScrollInProgress,
                        modifier = Modifier.weight(1f),
                    ) { Text(stringResource(R.string.photo_preview_retake)) }
                    OutlinedButton(
                        onClick = { onRemovePhoto(pager.currentPage) },
                        enabled = !submitting && current != null && !pager.isScrollInProgress,
                        modifier = Modifier.weight(1f),
                    ) { Text(stringResource(R.string.photo_preview_delete)) }
                    OutlinedButton(
                        onClick = onAddPhoto,
                        enabled = !submitting && photos.size < maxPhotos,
                        modifier = Modifier.weight(1f),
                    ) { Text(stringResource(R.string.photo_preview_add_more)) }
                }
                Button(
                    onClick = onSubmit,
                    enabled = !submitting && current != null && current in readyPhotos && !pager.isScrollInProgress,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                ) {
                    if (submitting) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.photo_preview_uploading))
                    } else Text(stringResource(R.string.photo_preview_confirm_upload))
                }
            }
        }
    }
}

private data class PendingPhotoPreviewState(
    val bitmap: Bitmap? = null,
    val isBlurry: Boolean = false,
    val finished: Boolean = false,
)

@Composable
private fun PendingPhotoPreview(
    uri: Uri,
    description: String,
    imageModifier: Modifier,
    onReady: (Boolean, Boolean) -> Unit,
) {
    val context = LocalContext.current
    var reload by remember(uri) { mutableIntStateOf(0) }
    val state by produceState(PendingPhotoPreviewState(), uri, reload) {
        value = PendingPhotoPreviewState()
        val result = withContext(Dispatchers.IO) {
            try {
                val bitmap = loadPendingPhoto(context, uri)
                val blurry = bitmap?.let { PhotoSharpness.isLikelyBlurry(it) } ?: false
                PendingPhotoPreviewState(bitmap, blurry, finished = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                PendingPhotoPreviewState(finished = true)
            }
        }
        value = result
    }
    LaunchedEffect(uri, state) { onReady(state.finished && state.bitmap != null, state.isBlurry) }
    Box(Modifier.fillMaxSize().clip(RectangleShape), contentAlignment = Alignment.Center) {
        state.bitmap?.let { bitmap ->
            Image(bitmap.asImageBitmap(), description, imageModifier, contentScale = ContentScale.Fit)
        }
        if (!state.finished) CircularProgressIndicator()
        else if (state.bitmap == null) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.photo_preview_load_failed), color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { onReady(false, false); reload++ }) { Text(stringResource(R.string.photo_preview_reload)) }
            }
        }
    }
}

/** Bound preview memory while retaining enough detail to inspect handwriting. */
private fun loadPendingPhoto(context: Context, uri: Uri): Bitmap? {
    val maxDimension = 2560
    if (Build.VERSION.SDK_INT >= 28) {
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val longest = max(info.size.width, info.size.height)
            if (longest > maxDimension) {
                val ratio = maxDimension.toFloat() / longest
                decoder.setTargetSize((info.size.width * ratio).roundToInt().coerceAtLeast(1),
                    (info.size.height * ratio).roundToInt().coerceAtLeast(1))
            }
        }
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    var sampleSize = 1
    while (max(bounds.outWidth, bounds.outHeight) / sampleSize > maxDimension) sampleSize *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
    return context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
}

/**
 * Estimates whether a scanned homework photo is out of focus by checking edge
 * crispness on the strongest stroke pixels (immune to mostly-blank pages).
 */
internal object PhotoSharpness {
    private const val ANALYSIS_MAX_DIM = 800
    private const val MIN_STROKE_GRADIENT = 25.0
    private const val BLUR_P99_LAPLACIAN_THRESHOLD = 215.0
    private const val BLUR_LAP_TO_GRAD_THRESHOLD = 0.185

    fun isLikelyBlurry(bitmap: Bitmap): Boolean {
        val longest = max(bitmap.width, bitmap.height)
        if (longest < 32) return false
        val scale = (ANALYSIS_MAX_DIM.toFloat() / longest).coerceAtMost(1f)
        val w = (bitmap.width * scale).roundToInt().coerceAtLeast(16)
        val h = (bitmap.height * scale).roundToInt().coerceAtLeast(16)
        val scaled = if (w == bitmap.width && h == bitmap.height) bitmap
        else Bitmap.createScaledBitmap(bitmap, w, h, true)
        return try {
            val pixels = IntArray(w * h)
            scaled.getPixels(pixels, 0, w, 0, 0, w, h)
            val luma = ByteArray(w * h) { i ->
                val c = pixels[i]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                ((77 * r + 150 * g + 29 * b) shr 8).toByte()
            }
            isLikelyBlurryLuma(luma, w, h)
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    }

    internal fun isLikelyBlurryLuma(luma: ByteArray, width: Int, height: Int): Boolean {
        if (width < 16 || height < 16 || luma.size < width * height) return false
        val x0 = (width * 0.1).roundToInt().coerceAtLeast(1)
        val x1 = (width * 0.9).roundToInt().coerceAtMost(width - 2)
        val y0 = (height * 0.1).roundToInt().coerceAtLeast(1)
        val y1 = (height * 0.9).roundToInt().coerceAtMost(height - 2)
        if (x1 <= x0 || y1 <= y0) return false

        val count = (x1 - x0 + 1) * (y1 - y0 + 1)
        val grads = FloatArray(count)
        val laps = FloatArray(count)
        var idx = 0
        for (y in y0..y1) {
            val rowUp = (y - 1) * width
            val rowMid = y * width
            val rowDn = (y + 1) * width
            for (x in x0..x1) {
                val tl = luma[rowUp + x - 1].toInt() and 0xFF
                val t = luma[rowUp + x].toInt() and 0xFF
                val tr = luma[rowUp + x + 1].toInt() and 0xFF
                val l = luma[rowMid + x - 1].toInt() and 0xFF
                val c = luma[rowMid + x].toInt() and 0xFF
                val r = luma[rowMid + x + 1].toInt() and 0xFF
                val bl = luma[rowDn + x - 1].toInt() and 0xFF
                val b = luma[rowDn + x].toInt() and 0xFF
                val br = luma[rowDn + x + 1].toInt() and 0xFF

                val gx = (-tl + tr - 2 * l + 2 * r - bl + br).toDouble()
                val gy = (-tl - 2 * t - tr + bl + 2 * b + br).toDouble()
                grads[idx] = hypot(gx, gy).toFloat()
                laps[idx] = abs(t + b + l + r - 4 * c).toFloat()
                idx++
            }
        }

        val sortedGrads = grads.copyOf().apply { sort() }
        val sortedLaps = laps.copyOf().apply { sort() }
        val p95Grad = sortedGrads[((count - 1) * 0.95).roundToInt()].toDouble()
        val p99Lap = sortedLaps[((count - 1) * 0.99).roundToInt()].toDouble()
        val gradCutoff = max(p95Grad, MIN_STROKE_GRADIENT)

        var lapSum = 0.0
        var gradSum = 0.0
        var strokePixels = 0
        for (i in 0 until count) {
            if (grads[i] >= gradCutoff) {
                lapSum += laps[i]
                gradSum += grads[i]
                strokePixels++
            }
        }
        if (strokePixels == 0 || gradSum <= 0.0) return false
        val lapToGrad = lapSum / gradSum
        return p99Lap < BLUR_P99_LAPLACIAN_THRESHOLD && lapToGrad < BLUR_LAP_TO_GRAD_THRESHOLD
    }
}
