package com.homeworkbuddy

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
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
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun PdfAttachmentButtons(task: HomeworkTask) {
    val attachments = task.attachments.filter { it.isPdf }
    if (attachments.isEmpty()) return
    var selected by remember(task.id) { mutableStateOf<HomeworkAttachment?>(null) }
    attachments.forEach { attachment ->
        FilledTonalButton(onClick = { selected = attachment }) {
            Text(if (attachments.size == 1) stringResource(R.string.pdf_preview) else stringResource(R.string.pdf_preview_named, attachment.name))
        }
    }
    selected?.let { attachment ->
        key(attachment.url) { PdfAttachmentViewer(attachment) { selected = null } }
    }
}

@Composable
private fun PdfAttachmentViewer(attachment: HomeworkAttachment, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var file by remember { mutableStateOf<File?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var page by remember { mutableIntStateOf(0) }
    var pageCount by remember { mutableIntStateOf(0) }
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var scale by remember(page) { mutableFloatStateOf(1f) }
    var offset by remember(page) { mutableStateOf(Offset.Zero) }
    val transform = rememberTransformableState { zoom, pan, _ ->
        scale = (scale * zoom).coerceIn(1f, 4f)
        offset = if (scale == 1f) Offset.Zero else offset + pan
    }
    LaunchedEffect(attachment.url, retry) {
        file = null
        error = null
        page = 0
        pageCount = 0
        bitmap = null
        val temporary = File.createTempFile("homework-preview-", ".pdf", context.cacheDir)
        try {
            HomeworkApi(context).downloadPdf(attachment.url, temporary)
            file = temporary
            awaitCancellation()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = failure.message ?: context.getString(R.string.pdf_download_failed)
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { temporary.delete() }
        }
    }
    LaunchedEffect(file, page) {
        bitmap = null
        val source = file ?: return@LaunchedEffect
        try {
            val rendered = withContext(Dispatchers.IO) {
                ParcelFileDescriptor.open(source, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                    PdfRenderer(descriptor).use { renderer ->
                        val count = renderer.pageCount
                        check(count > 0) { context.getString(R.string.pdf_no_pages) }
                        renderer.openPage(page).use { pdfPage ->
                            // Bound memory even for unusually large PDF page dimensions.
                            val ratio = 2000f / maxOf(pdfPage.width, pdfPage.height)
                            val image = Bitmap.createBitmap(
                                (pdfPage.width * ratio).toInt().coerceAtLeast(1),
                                (pdfPage.height * ratio).toInt().coerceAtLeast(1),
                                Bitmap.Config.ARGB_8888,
                            )
                            image.eraseColor(android.graphics.Color.WHITE)
                            pdfPage.render(image, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            image to count
                        }
                    }
                }
            }
            bitmap = rendered.first
            pageCount = rendered.second
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = context.getString(R.string.pdf_preview_failed)
        }
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize().padding(16.dp)) {
            Column(Modifier.fillMaxSize().padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(attachment.name.ifBlank { stringResource(R.string.pdf_attachment_default) }, Modifier.weight(1f))
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) }
                }
                Box(Modifier.weight(1f).fillMaxWidth().clipToBounds(), contentAlignment = Alignment.Center) {
                    if (error != null) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(error.orEmpty())
                            TextButton(onClick = { retry++ }) { Text(stringResource(R.string.retry)) }
                        }
                    } else {
                        bitmap?.let { image ->
                            Image(image.asImageBitmap(), stringResource(R.string.pdf_page_desc, page + 1),
                                Modifier.fillMaxSize().transformable(transform).graphicsLayer {
                                    scaleX = scale
                                    scaleY = scale
                                    translationX = offset.x
                                    translationY = offset.y
                                }, contentScale = ContentScale.Fit)
                        } ?: CircularProgressIndicator()
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { page-- }, enabled = page > 0 && bitmap != null && error == null) { Text(stringResource(R.string.previous_page)) }
                    Text(if (pageCount > 0) "${page + 1} / $pageCount" else stringResource(R.string.loading))
                    TextButton(onClick = { page++ }, enabled = page + 1 < pageCount && bitmap != null && error == null) { Text(stringResource(R.string.next_page)) }
                }
            }
        }
    }
}
