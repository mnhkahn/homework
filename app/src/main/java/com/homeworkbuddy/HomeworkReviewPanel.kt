package com.homeworkbuddy

import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.File

@Composable
internal fun HomeworkReviewDialog(
    task: HomeworkTask,
    content: HomeworkReviewContent?,
    reviewLoading: Boolean,
    reviewError: String?,
    refreshing: Boolean,
    submitting: Boolean,
    onRefreshReview: () -> Unit,
    onDismiss: () -> Unit,
    onSubmitCorrection: () -> Unit,
) {
    var textSize by rememberSaveable(task.id) { mutableIntStateOf(22) }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false),
    ) {
        Surface(
            // Some tablet navigation modes report no bottom inset to a Dialog.
            // Keep the action above the system Back/Home area even then.
            modifier = Modifier.fillMaxSize().systemBarsPadding()
                .padding(start = 12.dp, top = 12.dp, end = 12.dp, bottom = 80.dp),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    HomeworkTaskTitle(task, Modifier.weight(1f), fontSize = 22.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = { textSize -= 2 }, enabled = textSize > 18) { Text(stringResource(R.string.review_font_smaller)) }
                    OutlinedButton(onClick = { textSize += 2 }, enabled = textSize < 32) { Text(stringResource(R.string.review_font_larger)) }
                }
                task.gradeResult?.let { HomeworkGradeBadge(it) }
                HomeworkReviewPanel(
                    content = content,
                    loading = reviewLoading,
                    error = reviewError,
                    onRefresh = onRefreshReview,
                    textSize = textSize.sp,
                    modifier = Modifier.fillMaxWidth().weight(1f),
                )
                HorizontalDivider()
                if (task.canCorrect) {
                    Button(
                        onClick = onSubmitCorrection,
                        enabled = !submitting && !refreshing,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    ) { Text(stringResource(R.string.review_submit_correction), fontSize = 20.sp) }
                } else {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.review_done_reading)) }
                }
            }
        }
    }
}

@Composable
private fun HomeworkReviewPanel(
    content: HomeworkReviewContent?,
    loading: Boolean,
    error: String?,
    onRefresh: () -> Unit,
    textSize: TextUnit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val api = remember(context) { HomeworkApi(context) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.review_title), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = onRefresh, enabled = !loading) { Text(stringResource(R.string.review_refresh)) }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (loading) CircularProgressIndicator()
        if (content != null && content.reviews.isEmpty()) Text(stringResource(R.string.review_empty))
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(content?.reviews.orEmpty(), key = { it.id }) { review ->
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val pattern = stringResource(R.string.date_format_month_day_time)
                        val date = runCatching { java.time.OffsetDateTime.parse(review.date).atZoneSameInstant(java.time.ZoneId.systemDefault()).format(java.time.format.DateTimeFormatter.ofPattern(pattern, AppLocaleManager.getEffectiveLocale(context))) }.getOrDefault(review.date)
                        Text(stringResource(if (review.id == content?.reviews?.firstOrNull()?.id) R.string.review_latest_date else R.string.review_history_date, date))
                        review.gradeResult?.let { HomeworkGradeBadge(it, stringResource(R.string.review_this_grade)) }
                        review.hasErrors?.let { Text(stringResource(if (it) R.string.review_has_errors else R.string.review_passed)) }
                        if (review.type == "text") {
                            SelectionContainer {
                                HomeworkLinkedText(
                                    review.displayText,
                                    style = LocalTextStyle.current.copy(fontSize = textSize, lineHeight = textSize * 1.5f),
                                )
                            }
                        } else {
                            val attachment = content?.attachments?.get(review.attachmentId)
                            when {
                                attachment == null -> Text(stringResource(R.string.review_attachment_missing))
                                review.type == "image" && attachment.isReviewImage -> ReviewImage(attachment, api)
                                review.type == "audio" && attachment.isReviewAudio -> ReviewAudio(attachment, api)
                                else -> Text(stringResource(R.string.review_attachment_mismatch))
                            }
                        }
                    }
                }
            }
        }
    }
}

internal val HomeworkAttachment.isReviewImage: Boolean get() =
    mimeType.startsWith("image/", true) || name.substringAfterLast('.').lowercase() in setOf("jpg", "jpeg", "png", "webp", "gif")
internal val HomeworkAttachment.isReviewAudio: Boolean get() =
    mimeType.startsWith("audio/", true) || name.substringAfterLast('.').lowercase() in setOf("m4a", "mp3", "wav", "aac", "ogg", "opus", "amr", "3gp")

@Composable
private fun ReviewImage(attachment: HomeworkAttachment, api: HomeworkApi) {
    var expanded by remember(attachment.url) { mutableStateOf(false) }
    val bitmap by produceState<android.graphics.Bitmap?>(null, attachment.url) { value = api.loadPhoto(attachment.url) }
    bitmap?.let {
        Image(it.asImageBitmap(), stringResource(R.string.review_image_desc), Modifier.fillMaxWidth().heightIn(max = 480.dp).clickable { expanded = true }, contentScale = ContentScale.Fit)
    }
    TextButton(onClick = { expanded = true }) { Text(stringResource(R.string.review_view_image_zoom)) }
    if (expanded) PhotoViewer(listOf(attachment.url), api) { expanded = false }
}

@Composable
private fun ReviewAudio(attachment: HomeworkAttachment, api: HomeworkApi) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val file = remember(attachment.url) { File.createTempFile("review-audio-", ".audio", context.cacheDir) }
    val player = remember(attachment.url) { MediaPlayer() }
    val manager = remember { context.getSystemService(AudioManager::class.java) }
    val attributes = remember { AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build() }
    var playing by remember(attachment.url) { mutableStateOf(false) }
    val focus = remember(player) {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener { change -> if (change < 0) { runCatching { player.pause() }; playing = false } }
            .build()
    }
    var prepared by remember(attachment.url) { mutableStateOf(false) }
    var loading by remember(attachment.url) { mutableStateOf(false) }
    var error by remember(attachment.url) { mutableStateOf<String?>(null) }
    DisposableEffect(player) {
        player.setAudioAttributes(attributes)
        player.setOnCompletionListener { playing = false; manager.abandonAudioFocusRequest(focus) }
        player.setOnErrorListener { _, _, _ ->
            error = context.getString(R.string.review_audio_play_failed); loading = false; playing = false; prepared = false
            manager.abandonAudioFocusRequest(focus)
            true
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                runCatching { player.pause() }; playing = false
                manager.abandonAudioFocusRequest(focus)
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            player.release()
            manager.abandonAudioFocusRequest(focus)
            file.delete()
        }
    }
    Button(enabled = !loading, onClick = {
        if (playing) {
            player.pause(); playing = false; manager.abandonAudioFocusRequest(focus)
        } else scope.launch {
            loading = true; error = null
            try {
                if (!prepared) {
                    api.downloadAttachment(attachment.url, file)
                    player.reset()
                    player.setAudioAttributes(attributes)
                    player.setDataSource(file.absolutePath)
                    val ready = kotlinx.coroutines.CompletableDeferred<Unit>()
                    player.setOnPreparedListener { ready.complete(Unit) }
                    player.setOnErrorListener { _, _, _ ->
                        val msg = context.getString(R.string.review_audio_unsupported)
                        ready.completeExceptionally(IllegalStateException(msg))
                        error = msg; playing = false; prepared = false
                        manager.abandonAudioFocusRequest(focus)
                        true
                    }
                    player.prepareAsync()
                    kotlinx.coroutines.withTimeout(15_000) { ready.await() }
                    prepared = true
                }
                check(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) { context.getString(R.string.review_audio_foreground_required) }
                check(manager.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) { context.getString(R.string.review_audio_focus_failed) }
                player.start(); playing = true
            } catch (cancelled: CancellationException) { file.delete(); throw cancelled }
            catch (failure: Exception) {
                error = failure.message ?: context.getString(R.string.review_audio_load_failed); prepared = false
                manager.abandonAudioFocusRequest(focus)
            }
            finally { loading = false }
        }
    }) { Text(stringResource(if (loading) R.string.review_audio_loading else if (playing) R.string.review_audio_pause else R.string.review_audio_play)) }
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
}
