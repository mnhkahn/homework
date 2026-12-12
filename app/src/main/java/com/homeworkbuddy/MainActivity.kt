package com.homeworkbuddy

import android.Manifest
import android.app.Activity
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import android.view.MotionEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.annotation.StringRes
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.time.LocalDate
import java.time.LocalTime
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private val Sky @Composable get() = LocalHomeColors.current.sky
private val Sun @Composable get() = LocalHomeColors.current.sun
private val Leaf @Composable get() = LocalHomeColors.current.leaf
private val Ink = Color(0xFF263238)
private val Primary @Composable get() = LocalHomeColors.current.primary
private val TodoSurface @Composable get() = LocalHomeColors.current.sky
private val OverdueSurface = Color(0xFFFFE8E6)
private val OverdueInk = Color(0xFFB3261E)

private fun copyHomeworkRecording(context: Context, source: Uri): Uri {
    val extension = source.lastPathSegment?.substringAfterLast('.', "")
        ?.lowercase()?.takeIf { it.matches(Regex("[a-z0-9]{2,5}")) } ?: "m4a"
    val directory = File(context.filesDir, "pending-audio").apply { mkdirs() }
    val destination = File(directory, "recording-${System.currentTimeMillis()}.$extension")
    val input = context.contentResolver.openInputStream(source) ?: error(context.getString(R.string.error_read_system_recording))
    input.use { stream -> FileOutputStream(destination).use { output -> stream.copyTo(output) } }
    return Uri.fromFile(destination)
}

private fun deletePendingHomeworkRecording(context: Context, uri: Uri?) {
    val file = uri?.path?.let(::File) ?: return
    if (file.parentFile == File(context.filesDir, "pending-audio")) file.delete()
}

internal fun elapsedLabel(seconds: Int): String {
    val minutes = seconds.coerceAtLeast(0) / 60
    val remainder = seconds.coerceAtLeast(0) % 60
    return "%02d:%02d".format(minutes, remainder)
}

private fun homeworkTimeLabel(epochSeconds: Long): String =
    Instant.ofEpochSecond(epochSeconds).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm"))

private data class MelodyNote(val frequency: Double, val durationMs: Int)

private fun shortFanfare(vararg notes: Double) = notes.map { MelodyNote(it, 180) }

// Original C-major "all done" melody: a rising phrase, a small answer, then a bright resolution.
private val AllDoneMelody = listOf(
    MelodyNote(392.00, 220), MelodyNote(523.25, 220), MelodyNote(659.25, 260), MelodyNote(783.99, 420),
    MelodyNote(659.25, 180), MelodyNote(698.46, 180), MelodyNote(783.99, 260), MelodyNote(1_046.50, 520),
    MelodyNote(880.00, 180), MelodyNote(783.99, 180), MelodyNote(659.25, 220), MelodyNote(783.99, 220),
    MelodyNote(1_046.50, 700),
)

private data class CelebrationVariant(
    @StringRes val headlineRes: Int,
    @StringRes val encouragementRes: Int,
    val melody: List<MelodyNote>,
    val colors: List<Color>,
)

private data class CelebrationEvent(val taskTitle: String, val allTasksComplete: Boolean, val completedEarly: Boolean = false, val isCorrection: Boolean = false)
private data class PhotoLoadState(val bitmap: Bitmap? = null, val finished: Boolean = false)

private val CelebrationVariants = listOf(
    CelebrationVariant(R.string.celebrate_v1_headline, R.string.celebrate_v1_body, shortFanfare(523.25, 659.25, 783.99, 1_046.50), listOf(Color(0xFFFFD166), Color(0xFFFF70A6), Color(0xFF70D6FF))),
    CelebrationVariant(R.string.celebrate_v2_headline, R.string.celebrate_v2_body, shortFanfare(659.25, 783.99, 1_046.50, 783.99), listOf(Color(0xFF9BEEA0), Color(0xFFFFB86B), Color(0xFFA0C4FF))),
    CelebrationVariant(R.string.celebrate_v3_headline, R.string.celebrate_v3_body, shortFanfare(392.00, 523.25, 659.25, 783.99), listOf(Color(0xFFFF9FB2), Color(0xFFFFD166), Color(0xFFCDB4DB))),
    CelebrationVariant(R.string.celebrate_v4_headline, R.string.celebrate_v4_body, shortFanfare(523.25, 783.99, 659.25, 1_046.50), listOf(Color(0xFF70D6FF), Color(0xFFFF70A6), Color(0xFFB9FBC0))),
    CelebrationVariant(R.string.celebrate_v5_headline, R.string.celebrate_v5_body, shortFanfare(440.00, 554.37, 659.25, 880.00), listOf(Color(0xFFFFC857), Color(0xFFBDB2FF), Color(0xFF8EECF5))),
)

private val AllDoneCelebrationVariants = listOf(
    CelebrationVariant(R.string.celebrate_all1_headline, R.string.celebrate_all1_body, AllDoneMelody, listOf(Color(0xFFFFD166), Color(0xFFFF70A6), Color(0xFF70D6FF), Color(0xFFB9FBC0), Color(0xFFCDB4DB))),
    CelebrationVariant(R.string.celebrate_all2_headline, R.string.celebrate_all2_body, AllDoneMelody, listOf(Color(0xFFFFC857), Color(0xFF8EECF5), Color(0xFFFF9FB2), Color(0xFF9BEEA0), Color(0xFFBDB2FF))),
    CelebrationVariant(R.string.celebrate_all3_headline, R.string.celebrate_all3_body, AllDoneMelody, listOf(Color(0xFFFFB86B), Color(0xFFA0C4FF), Color(0xFFFF70A6), Color(0xFFB9FBC0), Color(0xFFFFD166))),
)

/** A short, gentle fanfare generated locally so the celebration needs no media asset or network. */
private object CelebrationSound {
    private const val sampleRate = 44_100
    private var activeTrack: AudioTrack? = null

    @Synchronized
    fun play(melody: List<MelodyNote>) {
        activeTrack?.runCatching { stop(); release() }
        val noteSamples = melody.map { (sampleRate * it.durationMs / 1_000.0).toInt() }
        val samples = ByteArray(noteSamples.sum() * 2)
        var startSample = 0
        melody.forEachIndexed { noteIndex, note ->
            val samplesForNote = noteSamples[noteIndex]
            repeat(samplesForNote) { sampleIndex ->
                val envelope = (1f - sampleIndex.toFloat() / samplesForNote) * .22f
                val phase = 2.0 * Math.PI * note.frequency * sampleIndex / sampleRate
                val wave = (sin(phase) + .25 * sin(phase * 2.0)) * envelope
                val value = (wave * Short.MAX_VALUE).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                val offset = (startSample + sampleIndex) * 2
                samples[offset] = (value.toInt() and 0xff).toByte()
                samples[offset + 1] = (value.toInt() shr 8).toByte()
            }
            startSample += samplesForNote
        }
        val track = AudioTrack.Builder()
            // Both modes maintain a minimum STREAM_MUSIC volume. Use matching media
            // usage instead of the system-sonification stream, which some devices
            // independently silence even when the configured study volume is audible.
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(sampleRate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(samples.size)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        track.write(samples, 0, samples.size)
        track.play()
        activeTrack = track
        Handler(Looper.getMainLooper()).postDelayed({
            if (activeTrack === track) {
                track.runCatching { stop(); release() }
                activeTrack = null
            }
        }, melody.sumOf { it.durationMs }.toLong() + 150)
    }
}

class MainActivity : ComponentActivity() {
    private var appliedLanguage: AppLanguage = AppLanguage.SYSTEM

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocaleManager.wrapContext(newBase))
    }

    private val recordingScreenLock by lazy {
        ViewModelProvider(this)[RecordingScreenLock::class.java]
    }

    fun keepScreenOnForRecording() = recordingScreenLock.acquire()

    fun finishRecordingScreenProtection() = recordingScreenLock.release()

    private val screenTimeoutHandler = Handler(Looper.getMainLooper())
    private var homeworkInProgress = false
    private val clearKeepScreenOn = Runnable {
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
    private val dimStudyScreen = Runnable {
        if (homeworkInProgress || (isCharging() && KioskPolicy(this).mode() == KioskMode.STUDY)) {
            window.attributes = window.attributes.apply { screenBrightness = IDLE_STUDY_BRIGHTNESS }
        }
    }

    private fun isCharging(): Boolean {
        val battery = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return false
        return when (battery.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)) {
            BatteryManager.BATTERY_STATUS_CHARGING, BatteryManager.BATTERY_STATUS_FULL -> true
            else -> false
        }
    }

    private fun restoreStudyBrightness() {
        window.attributes = window.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
    }

    /** Keep assignments visible, with dimming after inactivity. */
    fun setHomeworkInProgress(inProgress: Boolean) {
        homeworkInProgress = inProgress
        extendStudyScreenTimeout()
    }

    /**
     * When plugged in, keep the current app visible in either mode.  Learning
     * mode additionally dims on charging. Assignments dim on either power source.
     */
    private fun extendStudyScreenTimeout() {
        if (homeworkInProgress) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            screenTimeoutHandler.removeCallbacks(clearKeepScreenOn)
            screenTimeoutHandler.removeCallbacks(dimStudyScreen)
            restoreStudyBrightness()
            screenTimeoutHandler.postDelayed(dimStudyScreen, STUDY_SCREEN_IDLE_DIM_MS)
            return
        }
        val studyMode = KioskPolicy(this).mode() == KioskMode.STUDY
        if (!studyMode && !isCharging()) {
            clearStudyScreenTimeout()
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        screenTimeoutHandler.removeCallbacks(clearKeepScreenOn)
        screenTimeoutHandler.removeCallbacks(dimStudyScreen)
        restoreStudyBrightness()
        if (isCharging()) {
            if (studyMode) screenTimeoutHandler.postDelayed(dimStudyScreen, STUDY_SCREEN_IDLE_DIM_MS)
        } else {
            screenTimeoutHandler.postDelayed(clearKeepScreenOn, STUDY_SCREEN_AWAKE_MS)
        }
    }

    private fun clearStudyScreenTimeout() {
        screenTimeoutHandler.removeCallbacks(clearKeepScreenOn)
        screenTimeoutHandler.removeCallbacks(dimStudyScreen)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        restoreStudyBrightness()
    }

    private val modeChangeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == KioskPolicy.ACTION_MODE_CHANGED) {
                // We are the foreground activity, so this can reliably invoke
                // stopLockTask right when the scheduled study period ends.
                KioskPolicy(this@MainActivity).applyForCurrentTime(this@MainActivity)
                extendStudyScreenTimeout()
            }
        }
    }
    private val batteryChangeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // Assignment dimming is independent of power; battery updates are
            // not user activity and must not restart its inactivity timer.
            if (!homeworkInProgress) extendStudyScreenTimeout()
        }
    }

    var trelloAuthorizationRevision by mutableIntStateOf(0)
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appliedLanguage = AppLocaleManager.getLanguage(this)
        if (HomeworkApi.saveAuthorizationResult(this, intent?.data)) trelloAuthorizationRevision++
        if (!BuildConfig.PLAY_DISTRIBUTION) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
            KioskPolicy(this).scheduleNextTransitions()
        }
        setContent { HomeworkBuddyApp() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (HomeworkApi.saveAuthorizationResult(this, intent.data)) trelloAuthorizationRevision++
        ensureTeacherConnection()
    }

    override fun onStart() {
        super.onStart()
        // A foreground Activity is the most reliable and Android-compliant
        // opportunity to revive a foreground service that HyperOS may have
        // reclaimed while the tablet was idle.
        ensureTeacherConnection()
        ContextCompat.registerReceiver(
            this,
            modeChangeReceiver,
            IntentFilter(KioskPolicy.ACTION_MODE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        ContextCompat.registerReceiver(
            this,
            batteryChangeReceiver,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    private fun ensureTeacherConnection() {
        // Clearing the binding removes the config, so an explicit user
        // disconnect is never undone by an Activity lifecycle callback.
        if (!BuildConfig.PLAY_DISTRIBUTION && TeacherDeviceStore.config(this) != null) TeacherConnectionService.connect(this)
    }

    override fun onStop() {
        unregisterReceiver(modeChangeReceiver)
        unregisterReceiver(batteryChangeReceiver)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (AppLocaleManager.getLanguage(this) != appliedLanguage) {
            recreate()
            return
        }
        // Also handles returning via Home/back without a successful recording result.
        finishRecordingScreenProtection()
        KioskPolicy(this).apply {
            revokeSystemAudioPlaybackAccess()
            markManagedActivityForeground()
            if (!BuildConfig.PLAY_DISTRIBUTION) applyForCurrentTime(this@MainActivity)
        }
        extendStudyScreenTimeout()
    }

    override fun onPause() {
        clearStudyScreenTimeout()
        super.onPause()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val policy = KioskPolicy(this)
        if (policy.isDeviceOwner && policy.mode() == KioskMode.STUDY) {
            // MIUI's tablet window menu can issue a Home-like leave even while
            // Lock Task is active. Reassert the managed activity immediately.
            Handler(Looper.getMainLooper()).postDelayed({
                if (policy.shouldRestoreStudyTask()) {
                    policy.applyForCurrentTime(this, navigate = true)
                }
            }, 200)
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) extendStudyScreenTimeout()
        return super.dispatchTouchEvent(event)
    }

    companion object {
        private const val STUDY_SCREEN_AWAKE_MS = 3 * 60 * 1_000L
        private const val STUDY_SCREEN_IDLE_DIM_MS = 3 * 60 * 1_000L
        private const val IDLE_STUDY_BRIGHTNESS = 0.08f
    }
}

@Composable
private fun HomeworkBuddyApp() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val activity = context as? Activity
    val api = remember(context) { HomeworkApi(context) }
    val demoMode = remember(context) { PlayDemo.enabled(context) }
    val kioskPolicy = remember(context) { KioskPolicy(context) }
    val pendingStore = remember(context) { PendingSubmissionStore(context) }
    val previewRequirementsStore = remember(context) { PreviewRequirementsStore(context) }
    val remoteNoticeStore = remember(context) { RemoteNoticeStore(context) }
    val captureStatusStore = remember(context) { CaptureStatusStore(context) }
    val studyActivityStore = remember(context) { StudyActivityStore(context) }
    val pianoPracticeStore = remember(context) { PianoPracticeStore(context) }
    val taskCache = remember(context) { HomeworkCacheStore(context) }
    val activityStore = remember(context) { HomeworkActivityStore(context) }
    val scope = rememberCoroutineScope()
    val profile = remember(context) { context.getSharedPreferences("profile", Context.MODE_PRIVATE) }
    var childName by remember { mutableStateOf(profile.getString("child_name", "") ?: "") }
    var showParentGuide by remember {
        mutableStateOf(childName.isBlank() && !demoMode && !profile.getBoolean("parent_guide_seen", false))
    }
    // The home screen must only show work returned by the family service.  Keeping
    // preview tasks here made a fictional completed homework item survive a sync
    // with an otherwise empty board.
    var tasks by remember { mutableStateOf(taskCache.todayTasks()) }
    var weekTasks by remember { mutableStateOf(taskCache.weekTasks()) }
    var selectedDate by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(LocalDate.now()) }
    val visibleWeekStart = calendarWeekStart(selectedDate)
    var selectedId by remember { mutableStateOf("") }
    var detailTaskId by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    var remainingSeconds by remember { mutableIntStateOf(0) }
    var running by remember { mutableStateOf(tasks.any { it.status == TaskStatus.RUNNING }) }
    var taskStartedAtMillis by remember { mutableLongStateOf(tasks.firstOrNull { it.status == TaskStatus.RUNNING }?.startedAtEpochSeconds?.times(1_000) ?: 0L) }
    var taskElapsedSeconds by remember { mutableIntStateOf(0) }
    var showNameDialog by remember { mutableStateOf(childName.isBlank() && !demoMode) }
    var connected by remember { mutableStateOf(api.isConnected) }
    val tableBindingId = if (connected) api.tableBindingId else null
    var tableTasks by remember(tableBindingId) { mutableStateOf(taskCache.tableTasks(tableBindingId)) }
    var tableLoading by remember(tableBindingId) { mutableStateOf(tableBindingId != null) }
    var tableRefreshRequest by remember { mutableIntStateOf(0) }
    var tableError by remember(tableBindingId) { mutableStateOf<String?>(null) }
    var showConnectionDialog by remember { mutableStateOf(childName.isNotBlank() && !api.isConnected) }
    var authorizationStarted by remember { mutableStateOf(api.hasAuthorization) }
    var trelloBoards by remember { mutableStateOf<List<TrelloOption>>(emptyList()) }
    var selectedBoardId by remember { mutableStateOf("") }
    var connectionError by remember { mutableStateOf<String?>(null) }
    var authorizationExpired by remember { mutableStateOf(false) }
    var checkingAuthorization by remember { mutableStateOf(false) }
    var showTrelloVerification by remember { mutableStateOf(false) }
    var showTrelloDisclosure by remember { mutableStateOf(false) }
    var foreground by remember { mutableStateOf(true) }
    var refreshRequest by remember { mutableIntStateOf(0) }
    var refreshing by remember { mutableStateOf(false) }
    val dictationPhotoPrefs = remember(context) {
        context.getSharedPreferences("dictation_photo", android.content.Context.MODE_PRIVATE)
    }
    var dictationAwaitingPhoto by remember(dictationPhotoPrefs) {
        mutableStateOf(dictationPhotoPrefs.getStringSet("task_ids", null).orEmpty().toSet())
    }
    fun setDictationAwaitingPhoto(taskIds: Set<String>) {
        if (dictationAwaitingPhoto == taskIds) return
        dictationAwaitingPhoto = taskIds
        dictationPhotoPrefs.edit().putStringSet("task_ids", taskIds).apply()
    }
    var showSubmissionChoice by remember { mutableStateOf(false) }
    var showCameraConfirm by remember { mutableStateOf(false) }
    var showTextSubmission by remember { mutableStateOf(false) }
    var submissionText by remember { mutableStateOf("") }
    var capturePhoto by remember { mutableStateOf<Uri?>(null) }
    var pendingPhotos by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var retakePhotoIndex by remember { mutableStateOf<Int?>(null) }
    var initialPhotoPreviewIndex by remember { mutableIntStateOf(0) }
    var pendingAudio by remember { mutableStateOf<Uri?>(null) }
    var recordedAudioElapsedSeconds by remember { mutableIntStateOf(0) }
    var recordedAudioUri by remember { mutableStateOf<String?>(null) }
    var submissionTask by remember { mutableStateOf<HomeworkTask?>(null) }
    var submittingTaskId by remember { mutableStateOf<String?>(null) }
    var retryingPendingSubmissions by remember { mutableStateOf(false) }
    var celebration by remember { mutableStateOf<CelebrationEvent?>(null) }
    var kioskMode by remember { mutableStateOf(kioskPolicy.mode()) }
    var remoteNotice by remember { mutableStateOf(remoteNoticeStore.current()) }
    var captureStatus by remember { mutableStateOf(captureStatusStore.current()) }
    var studyActivity by remember { mutableStateOf(studyActivityStore.today()) }
    var systemNonAllowedApps by remember { mutableStateOf(kioskPolicy.todayNonAllowedAppUsage()) }
    var showBlockedApps by remember { mutableStateOf(false) }
    var teacherConnection by remember { mutableStateOf(TeacherConnectionState.snapshot()) }
    // Keep the header useful immediately; a network response only replaces this
    // default when it contains a non-blank slogan.
    var slogan by remember { mutableStateOf(DEFAULT_HOME_SLOGAN) }

    LaunchedEffect(captureStatusStore) {
        captureStatusStore.clearInterruptedCapture()
        captureStatus = captureStatusStore.current()
    }

    LaunchedEffect(Unit) {
        if (!BuildConfig.PLAY_DISTRIBUTION) runCatching { SloganApi.fetch() }.getOrNull()?.let { slogan = it }
    }

    DisposableEffect(remoteNoticeStore) {
        val listener = remoteNoticeStore.addChangeListener { remoteNotice = remoteNoticeStore.current() }
        onDispose { remoteNoticeStore.removeChangeListener(listener) }
    }

    DisposableEffect(captureStatusStore) {
        val mainHandler = Handler(Looper.getMainLooper())
        val listener = captureStatusStore.addChangeListener {
            mainHandler.post { captureStatus = captureStatusStore.current() }
        }
        onDispose { captureStatusStore.removeChangeListener(listener) }
    }

    DisposableEffect(studyActivityStore) {
        val mainHandler = Handler(Looper.getMainLooper())
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            mainHandler.post { studyActivity = studyActivityStore.today() }
        }
        studyActivityStore.addChangeListener(listener)
        onDispose { studyActivityStore.removeChangeListener(listener) }
    }

    DisposableEffect(Unit) {
        val mainHandler = Handler(Looper.getMainLooper())
        val listener: (TeacherConnectionSnapshot) -> Unit = { snapshot ->
            mainHandler.post { teacherConnection = snapshot }
        }
        TeacherConnectionState.addChangeListener(listener)
        onDispose { TeacherConnectionState.removeChangeListener(listener) }
    }

    LaunchedEffect(captureStatus?.atMillis, captureStatus?.active) {
        val status = captureStatus ?: return@LaunchedEffect
        delay((status.atMillis + 15 * 60 * 1_000L - System.currentTimeMillis()).coerceAtLeast(1_000L))
        captureStatus = captureStatusStore.current()
    }

    // A message is intentionally only for the current day. Recheck at local midnight
    // even if the home screen stays open all night.
    LaunchedEffect(remoteNoticeStore) {
        while (true) {
            val now = java.time.ZonedDateTime.now()
            val nextMidnight = now.toLocalDate().plusDays(1).atStartOfDay(now.zone)
            delay(java.time.Duration.between(now, nextMidnight).toMillis().coerceAtLeast(1_000L))
            remoteNotice = remoteNoticeStore.current()
            studyActivity = studyActivityStore.today()
            systemNonAllowedApps = kioskPolicy.todayNonAllowedAppUsage()
        }
    }

    // Exact alarms handle the normal case. This keeps an already-open home
    // screen accurate too, including on devices that decline exact alarms.
    LaunchedEffect(kioskPolicy) {
        while (true) {
            val next = kioskPolicy.mode()
            if (next != kioskMode) {
                kioskMode = next
                // Exact alarms can be delayed by MIUI. This foreground fallback
                // must therefore both release Lock Task *and* leave the homework
                // activity when the scheduled study period ends.
                kioskPolicy.applyForCurrentTime(activity, navigate = true)
            }
            delay(30_000)
        }
    }

    val dayTasks = remember(tableTasks, selectedDate) { homeworkTableForDate(tableTasks, selectedDate) }

    LaunchedEffect(tableBindingId, tableLoading, tableTasks) {
        if (!demoMode && (!tableLoading || tableTasks.isNotEmpty())) {
            HomeworkReminderScheduler.rescheduleEffortFromTasks(context, tableTasks)
        }
    }

    fun selectTask(task: HomeworkTask?) {
        selectedId = task?.id.orEmpty()
        remainingSeconds = (task?.estimatedMinutes ?: 0) * 60
        running = task?.status == TaskStatus.RUNNING
        taskStartedAtMillis = task?.startedAtEpochSeconds?.times(1_000) ?: 0L
        taskElapsedSeconds = if (running && taskStartedAtMillis > 0) {
            ((System.currentTimeMillis() - taskStartedAtMillis) / 1_000L).toInt().coerceAtLeast(0)
        } else 0
    }

    LaunchedEffect(selectedDate, dayTasks) {
        val current = dayTasks.firstOrNull { it.id == selectedId }
        if (current == null || (running && current.status.isSubmitted)) {
            selectTask(dayTasks.firstOrNull { it.status == TaskStatus.RUNNING } ?: dayTasks.firstOrNull { !it.status.isSubmitted })
        }
    }

    LaunchedEffect(dayTasks, selectedId, remainingSeconds, running, taskElapsedSeconds) {
        HomeworkStatusStore(context).save(dayTasks, selectedId, remainingSeconds, running, taskElapsedSeconds)
    }

    LaunchedEffect(running) {
        (activity as? MainActivity)?.setHomeworkInProgress(running)
    }

    LaunchedEffect(running, taskStartedAtMillis, selectedId) {
        if (!running || taskStartedAtMillis == 0L) return@LaunchedEffect
        while (running) {
            taskElapsedSeconds = ((System.currentTimeMillis() - taskStartedAtMillis) / 1_000L).toInt().coerceAtLeast(0)
            delay(1_000)
        }
    }

    var weekMarks by remember { mutableStateOf(FlowerCalendar(context).currentWeek()) }
    var historyRevision by remember { mutableIntStateOf(0) }
    var historicalWeekLoadedFor by remember { mutableStateOf<LocalDate?>(null) }

    LaunchedEffect(Unit) {
        CompletionHistoryStore(context).removeLegacyConfirmedMarks()
        historyRevision++
    }

    // The completion history is written by the submit/refresh paths before
    // tasks changes, so recomputing here always sees the latest records.
    LaunchedEffect(tasks, historyRevision, visibleWeekStart) {
        weekMarks = FlowerCalendar(context).weekOf(visibleWeekStart)
    }

    // An expired Trello token (HTTP 401) fails every request. Guide the parent
    // straight back into the authorization dialog instead of only showing a
    // bottom-corner sync error nobody acts on.
    fun reportSyncError(error: Throwable, fallback: String) {
        if (error is AuthorizationExpiredException) {
            api.clearAuthorization()
            connected = false
            authorizationStarted = false
            authorizationExpired = true
            trelloBoards = emptyList(); selectedBoardId = ""
            showConnectionDialog = true
        }
        connectionError = error.message ?: fallback
    }

    fun advanceAfterCompletion(taskId: String, photoPath: String? = null, isCorrection: Boolean? = null) {
        setDictationAwaitingPhoto(dictationAwaitingPhoto - taskId)
        if (!demoMode) HomeworkReminderScheduler.taskCompleted(context, taskId)
        val completedAt = System.currentTimeMillis() / 1_000
        activityStore.complete(taskId, completedAt)
        fun complete(task: HomeworkTask): HomeworkTask {
            val corrected = isCorrection ?: task.submitsCorrection
            return task.afterSubmission(corrected).copy(
                completedAtEpochSeconds = completedAt,
                updatedAtEpochSeconds = completedAt,
                photoPath = photoPath ?: task.photoPath,
                tableCard = task.tableCard?.copy(
                    listName = if (corrected) "已改错" else "已完成",
                    dueComplete = true,
                    completedAtMillis = completedAt * 1000,
                    updatedAtMillis = completedAt * 1000,
                ),
            )
        }
        tableTasks = tableTasks.map { if (it.id == taskId) complete(it) else it }
        tableBindingId?.let { taskCache.saveTable(it, tableTasks) }
        tableRefreshRequest++

        if (weekTasks.any { it.id == taskId }) {
            weekTasks = weekTasks.map { if (it.id == taskId) complete(it) else it }
            taskCache.saveWeek(weekTasks)
        }
        tasks = tasks.map { task ->
            if (task.id == taskId) complete(task) else task
        }
        taskCache.saveToday(tasks)
        if (selectedId == taskId) {
            val updated = homeworkTableForDate(tableTasks, selectedDate)
            val currentIndex = updated.indexOfFirst { it.id == taskId }
            val next = updated.drop(currentIndex + 1).firstOrNull { !it.status.isSubmitted }
                ?: updated.take(currentIndex.coerceAtLeast(0)).firstOrNull { !it.status.isSubmitted }
            selectTask(next)
        }
        // The flower is earned at the instant the final task is submitted.
        // Do not wait for the next day's import (or the next 60-second sync)
        // to make the calendar recalculate today's completed records.
        historyRevision++
    }

    fun celebrateRetriedSubmission(pending: PendingSubmission) {
        val task = (tasks + weekTasks + tableTasks).firstOrNull { it.id == pending.taskId }
        if (task != null) {
            val history = CompletionHistoryStore(context)
            history.noteTasks(listOf(task))
            history.recordCompletion(task.id, System.currentTimeMillis() / 1_000, task.dueDate.atTime(task.deadline).atZone(ZoneId.systemDefault()).toEpochSecond())
            advanceAfterCompletion(task.id, isCorrection = pending.isCorrection)
        }
        celebration = CelebrationEvent(
            task?.title ?: pending.taskTitle ?: "作业",
            allTasksComplete = false,
            completedEarly = task?.dueDate?.isAfter(LocalDate.now()) == true,
            isCorrection = pending.isCorrection || task?.isCorrection == true,
        )
    }

    fun hasPendingSubmission(task: HomeworkTask): Boolean = pendingStore.items().any {
        it.taskId == task.id &&
            (task.type == HomeworkTaskType.PREVIEW || it.previewRequirements != null || it.textContent != null)
    }

    fun openSubmission(task: HomeworkTask) {
        submissionTask = task
        showSubmissionChoice = true
    }

    fun previewRequirementsToSubmit(task: HomeworkTask): String? =
        if (task.type == HomeworkTaskType.PREVIEW) previewRequirementsStore.read() else null

    fun retryPendingSubmissions() {
        if (!connected || retryingPendingSubmissions || submittingTaskId != null || submissionTask != null) return
        retryingPendingSubmissions = true
        // This deliberately uses the screen scope instead of the refresh
        // LaunchedEffect. Starting another refresh must never cancel an upload.
        scope.launch {
            var uploadedAnything = false
            try {
                pendingStore.items().forEach { pending ->
                    if (pending.completionOnly) {
                        Log.i("HomeworkSubmit", "retry_local_recording task=${pending.taskId}")
                        runCatching { api.completeWithoutAttachment(pending.taskId, pending.isCorrection) }.onSuccess {
                            pendingStore.remove(pending.taskId)
                            celebrateRetriedSubmission(pending)
                            uploadedAnything = true
                        }
                    } else if (pending.textContent != null) {
                        runCatching {
                            api.submitText(pending.taskId, pending.textContent, pending.isCorrection, pending.submissionId,
                                retry = true, previewRequirements = pending.previewRequirements)
                        }.onSuccess {
                            pendingStore.remove(pending.taskId)
                            celebrateRetriedSubmission(pending)
                            uploadedAnything = true
                        }
                    } else if (pending.photoPaths.isEmpty()) {
                        Log.w("HomeworkSubmit", "drop_no_photo_retry task=${pending.taskId} submission=${pending.submissionId}")
                        pendingStore.remove(pending.taskId)
                    } else {
                        Log.i("HomeworkSubmit", "retry task=${pending.taskId} photos=${pending.photoPaths.size} submission=${pending.submissionId}")
                        runCatching {
                            api.submit(
                                pending.taskId,
                                pending.photoPaths.map(android.net.Uri::parse),
                                pending.isOvertime,
                                pending.submissionId,
                                pending.isCorrection,
                                pending.photoNamePrefix,
                                previewRequirements = pending.previewRequirements,
                                retry = true,
                            )
                        }.onSuccess {
                            pendingStore.remove(pending.taskId)
                            pending.photoPaths.mapNotNull { runCatching { Uri.parse(it) }.getOrNull() }
                                .forEach { deletePendingHomeworkRecording(context, it) }
                            celebrateRetriedSubmission(pending)
                            uploadedAnything = true
                        }
                    }
                }
            } finally {
                retryingPendingSubmissions = false
            }
            if (uploadedAnything) { historicalWeekLoadedFor = null; refreshRequest++ }
        }
    }

    fun recoverPhotoCapture() {
        if (pendingPhotos.isNotEmpty()) {
            showCameraConfirm = true
        } else if (submissionTask?.let { it.id in dictationAwaitingPhoto } == true) {
            submissionTask = null
        } else {
            showSubmissionChoice = true
        }
    }

    val scanPhoto = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val photo = capturePhoto
        val scannedPath = result.data?.getStringExtra(HomeworkScanActivity.EXTRA_RESULT_PATH)
        val saved = result.resultCode == Activity.RESULT_OK && photo != null && !scannedPath.isNullOrBlank() &&
            runCatching {
                File(scannedPath).inputStream().use { input ->
                    checkNotNull(context.contentResolver.openOutputStream(photo, "w")).use { output -> input.copyTo(output) }
                }
            }.isSuccess
        Log.i("HomeworkSubmit", "scan_result saved=$saved task=$selectedId")
        if (saved) {
            val replacement = retakePhotoIndex?.takeIf { it in pendingPhotos.indices }
            if (replacement != null) {
                val previous = pendingPhotos[replacement]
                pendingPhotos = pendingPhotos.toMutableList().also { it[replacement] = checkNotNull(photo) }
                initialPhotoPreviewIndex = replacement
                deletePendingHomeworkPhoto(context, previous)
            } else {
                pendingPhotos = (pendingPhotos + checkNotNull(photo)).take(MAX_HOMEWORK_PHOTOS)
                initialPhotoPreviewIndex = pendingPhotos.lastIndex
            }
            showCameraConfirm = true
        } else {
            if (result.resultCode == Activity.RESULT_OK) connectionError = context.getString(R.string.error_scan_save_failed)
            photo?.let { runCatching { context.contentResolver.delete(it, null, null) } }
            recoverPhotoCapture()
        }
        capturePhoto = null
        retakePhotoIndex = null
    }
    val recordAudio = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        (activity as? MainActivity)?.finishRecordingScreenProtection()
        if (result.resultCode == Activity.RESULT_OK) {
            val source = result.data?.data
            if (source == null) {
                connectionError = context.getString(R.string.error_recorder_no_file)
            } else {
                // The recorder's grant can be temporary. Keep an app-owned copy
                // for Trello uploads and offline retries, while retaining the
                // recorder URI separately for local playback/history.
                runCatching { copyHomeworkRecording(context, source) }
                    .onSuccess { uploadCopy ->
                        pendingAudio = uploadCopy
                        recordedAudioUri = source.toString()
                        recordedAudioElapsedSeconds = taskElapsedSeconds.takeIf { submissionTask?.id == selectedId } ?: 0
                        showCameraConfirm = true
                    }
                    .onFailure { error -> connectionError = context.getString(R.string.error_save_recording, error.message ?: context.getString(R.string.please_retry)) }
            }
        }
        KioskPolicy(context).revokeSystemRecorderAccess()
    }
    val requestCameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val photo = capturePhoto
        if (granted && photo != null) {
            runCatching {
                scanPhoto.launch(Intent(context, HomeworkScanActivity::class.java))
            }.onFailure {
                capturePhoto?.let { deletePendingHomeworkPhoto(context, it) }
                capturePhoto = null
                retakePhotoIndex = null
                recoverPhotoCapture()
                connectionError = context.getString(R.string.error_open_scanner_failed)
            }
        } else {
            photo?.let { deletePendingHomeworkPhoto(context, it) }
            capturePhoto = null
            retakePhotoIndex = null
            recoverPhotoCapture()
            connectionError = context.getString(R.string.error_camera_permission_needed)
        }
    }
    fun launchPhotoCapture(task: HomeworkTask, replacementIndex: Int? = null) {
        if (capturePhoto != null || submittingTaskId != null) return
        if (replacementIndex != null && replacementIndex !in pendingPhotos.indices) return
        if (replacementIndex == null && pendingPhotos.size >= MAX_HOMEWORK_PHOTOS) return
        retakePhotoIndex = replacementIndex
        val file = File(context.cacheDir, "photos/${task.id}-${System.currentTimeMillis()}.jpg").also { it.parentFile?.mkdirs() }
        capturePhoto = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            runCatching {
                scanPhoto.launch(Intent(context, HomeworkScanActivity::class.java))
            }.onFailure {
                capturePhoto?.let { deletePendingHomeworkPhoto(context, it) }
                capturePhoto = null
                retakePhotoIndex = null
                recoverPhotoCapture()
                connectionError = context.getString(R.string.error_open_scanner_failed)
            }
        } else requestCameraPermission.launch(Manifest.permission.CAMERA)
    }
    fun vocabularyPhotoRequiredFor(task: HomeworkTask): Boolean =
        task.type == HomeworkTaskType.WORD_MEMORIZATION && task.id in dictationAwaitingPhoto &&
            !task.status.isSubmitted && HomeworkTaskDetails.vocabularyWords(task).isNotEmpty()

    fun openDictationPhoto(task: HomeworkTask) {
        if (submittingTaskId != null || retryingPendingSubmissions || capturePhoto != null) return
        if (pendingStore.items().any { it.taskId == task.id }) {
            connectionError = context.getString(R.string.error_pending_sync_retry)
            retryPendingSubmissions()
            return
        }
        submissionTask = task
        showSubmissionChoice = false
        launchPhotoCapture(task)
    }

    val vocabulary = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val taskId = result.data?.getStringExtra(VocabularyActivity.EXTRA_TASK_ID)
            val task = (tasks + weekTasks + tableTasks).firstOrNull { it.id == taskId }
            when (task?.type) {
                HomeworkTaskType.ENGLISH_READING -> ReadingActivity.open(context, task)
                HomeworkTaskType.WORD_MEMORIZATION -> if (!task.status.isSubmitted) {
                    setDictationAwaitingPhoto(dictationAwaitingPhoto + task.id)
                    openDictationPhoto(task)
                }
                else -> Unit
            }
        }
    }
    val requestNotificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(connected, showNameDialog) {
        if (showNameDialog) return@LaunchedEffect
        if (BuildConfig.PLAY_DISTRIBUTION && (!connected || demoMode)) return@LaunchedEffect
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    DisposableEffect(context) {
        val activity = context as? ComponentActivity
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    foreground = true
                    captureStatus = captureStatusStore.current()
                    systemNonAllowedApps = kioskPolicy.todayNonAllowedAppUsage()
                    refreshRequest++
                }
                Lifecycle.Event.ON_STOP -> foreground = false
                else -> Unit
            }
        }
        activity?.lifecycle?.addObserver(observer)
        onDispose { activity?.lifecycle?.removeObserver(observer) }
    }

    // The calendar's future/current schedules come from the compact 待完成
    // query. Do not make them wait for the much slower completed-card audit.
    LaunchedEffect(connected, foreground, refreshRequest, visibleWeekStart) {
        if (!connected || !foreground) return@LaunchedEffect
        runCatching { api.weekScheduledTasks(visibleWeekStart) }.onSuccess { scheduledCards ->
            val completed = weekTasks.filter { it.status.isSubmitted }
            val scheduled = scheduledCards.map { fresh ->
                val old = weekTasks.firstOrNull { it.id == fresh.id }
                if (old?.status == TaskStatus.RUNNING && !fresh.status.isSubmitted && old.isCorrection == fresh.isCorrection) fresh.copy(status = TaskStatus.RUNNING, startedAtEpochSeconds = old.startedAtEpochSeconds) else fresh
            }
            weekTasks = (scheduled + completed).distinctBy { it.id }
            taskCache.saveWeek(weekTasks)
        }.onFailure { error ->
            if (error !is kotlinx.coroutines.CancellationException) {
                reportSyncError(error, context.getString(R.string.error_sync_week_schedule))
            }
        }
    }

    // Historical import is independent from the live queue.  A temporary
    // failure while reading today's 待完成 list must never prevent 8/6 and
    // other completed days from being recovered from Trello.
    LaunchedEffect(connected, foreground, refreshRequest, visibleWeekStart) {
        if (!connected || !foreground || historicalWeekLoadedFor == visibleWeekStart) return@LaunchedEffect
        runCatching { api.weekTasks(visibleWeekStart) }.onSuccess { weeklyCards ->
            weekTasks = (weeklyCards + weekTasks).distinctBy { it.id }
            taskCache.saveWeek(weekTasks)
            val history = CompletionHistoryStore(context)
            val completedCards = weeklyCards.filter { it.status.isSubmitted && it.completedAtEpochSeconds != null }
            val weekStart = visibleWeekStart
            val weekDays = (0L..6L).map(weekStart::plusDays)
            val ids = completedCards.mapTo(mutableSetOf()) { it.id }
            weekDays.forEach { history.removeTasks(it, ids) }
            completedCards.groupBy { card ->
                Instant.ofEpochSecond(requireNotNull(card.completedAtEpochSeconds))
                    .atZone(ZoneId.systemDefault()).toLocalDate()
            }.forEach { (date, dailyCards) ->
                history.noteTasks(dailyCards, date)
                val records = history.day(date)
                if (allHomeworkCompleted(records)) {
                    history.correctFinalMark(date, DayMark.FLOWER)
                }
            }
            historicalWeekLoadedFor = visibleWeekStart
            historyRevision++
        }.onFailure { error ->
            // Leaving composition (sleeping, rotating, or opening another
            // screen) cancels this effect. It is never a child-facing error.
            if (error is kotlinx.coroutines.CancellationException || error.message == "The coroutine scope left composition.") return@onFailure
            Log.e("HomeworkHistory", "weekly import failed", error)
            reportSyncError(error, context.getString(R.string.error_sync_week_history))
        }
    }

    LaunchedEffect(tableBindingId, foreground, refreshRequest, tableRefreshRequest) {
        val binding = tableBindingId ?: return@LaunchedEffect
        if (!foreground) return@LaunchedEffect
        while (true) {
            try {
                val remote = api.tableTasks(binding)
                if (api.tableBindingId != binding) return@LaunchedEffect
                val local = (weekTasks + tasks + tableTasks).associateBy { it.id }
                tableTasks = remote.map { task -> task.copy(photoPath = local[task.id]?.photoPath) }
                taskCache.saveTable(binding, tableTasks)
                tableError = null
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: AuthorizationExpiredException) {
                reportSyncError(error, context.getString(R.string.error_sync_table))
                return@LaunchedEffect
            } catch (error: Exception) {
                Log.w("HomeworkTable", "Unable to refresh homework table", error)
                tableError = context.getString(R.string.error_sync_table_retry)
            } finally {
                tableLoading = false
            }
            delay(60_000)
        }
    }

    LaunchedEffect(connected, foreground, refreshRequest) {
        if (!connected || !foreground) return@LaunchedEffect
        while (connected && foreground) {
            refreshing = true
            runCatching { api.syncActivity() }.onFailure { error ->
                if (error is kotlinx.coroutines.CancellationException) throw error
                Log.w("HomeworkActivity", "Activity sync deferred", error)
            }
            runCatching { api.activeTasks() }.onSuccess { remote ->
                val local = tasks.associateBy { it.id }
                val completionHistory = CompletionHistoryStore(context)
                val today = LocalDate.now()
                val merged = remote.map { fresh ->
                    local[fresh.id]?.let { old ->
                        if (fresh.status.isSubmitted) {
                            activityStore.complete(fresh.id, fresh.completedAtEpochSeconds ?: System.currentTimeMillis() / 1_000)
                            // A task turning COMPLETED here means an offline
                            // retry finished the upload; the completion was not
                            // recorded on this device yet.
                            if (!old.status.isSubmitted) {
                                completionHistory.recordCompletion(fresh.id, System.currentTimeMillis() / 1_000, today.atTime(fresh.deadline).atZone(ZoneId.systemDefault()).toEpochSecond(), old.startedAtEpochSeconds)
                            }
                            fresh.copy(startedAtEpochSeconds = fresh.startedAtEpochSeconds ?: old.startedAtEpochSeconds, photoPath = old.photoPath)
                        }
                        else fresh.copy(status = if (old.status == TaskStatus.RUNNING && !fresh.status.isSubmitted && old.isCorrection == fresh.isCorrection) TaskStatus.RUNNING else fresh.status, startedAtEpochSeconds = fresh.startedAtEpochSeconds ?: old.startedAtEpochSeconds, photoPath = old.photoPath)
                    } ?: fresh
                }
                tasks = merged
                taskCache.saveToday(merged)
                val freshById = merged.associateBy { it.id }
                weekTasks = weekTasks.map { freshById[it.id] ?: it }
                taskCache.saveWeek(weekTasks)
                // Replace only today's live queue; settled day marks live in
                // their own ledger and are not affected by this cleanup.
                completionHistory.clearDay(today, preserveEarlyCompletions = true)
                completionHistory.noteTasks(tasksDueOn(merged, today), today)
                historyRevision++
                connectionError = null
                runCatching { api.reminderTasks() }.onSuccess { planned ->
                    val current = tasks.associateBy { it.id }
                    val withLocalState = planned.filterNot { current[it.id]?.status?.isSubmitted == true }.map { remoteTask ->
                        val localTask = current[remoteTask.id]
                        if (localTask == null) remoteTask else remoteTask.copy(
                            status = if (localTask.status == TaskStatus.RUNNING) TaskStatus.RUNNING else remoteTask.status,
                            startedAtEpochSeconds = localTask.startedAtEpochSeconds,
                        )
                    }
                    if (!demoMode) HomeworkReminderScheduler.rescheduleFromTasks(context, withLocalState)
                }.onFailure { error ->
                    if (error is kotlinx.coroutines.CancellationException) throw error
                    if (error is AuthorizationExpiredException) reportSyncError(error, "")
                    else Log.w("HomeworkReminder", "Unable to refresh schedule; keeping the previous alarms", error)
                }
            }.onFailure { error ->
                // LaunchedEffect is cancelled when this screen leaves composition (for
                // example while the tablet sleeps). That is normal lifecycle behavior,
                // not a sync failure, so do not surface it as an error to the child.
                if (error is kotlinx.coroutines.CancellationException) throw error
                reportSyncError(error, context.getString(R.string.error_sync_today))
            }
            retryPendingSubmissions()
            refreshing = false
            delay(60_000)
        }
    }

    fun checkTrelloAuthorization() {
        if (checkingAuthorization) return
        if (!api.hasAuthorization) {
            connectionError = context.getString(R.string.error_trello_auth_not_received)
            return
        }
        checkingAuthorization = true
        scope.launch {
            try {
                if (api.restoreBinding()) {
                    connected = true; showConnectionDialog = false; authorizationExpired = false
                    connectionError = null; refreshRequest++
                } else {
                    val values = api.boards()
                    trelloBoards = values; selectedBoardId = values.firstOrNull()?.id.orEmpty()
                    connectionError = if (values.isEmpty()) {
                        context.getString(if (BuildConfig.PLAY_DISTRIBUTION) R.string.error_trello_no_private_board else R.string.error_trello_no_board)
                    } else null
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (error is AuthorizationExpiredException) reportSyncError(error, "")
                else connectionError = error.message ?: context.getString(R.string.error_trello_read_boards)
            } finally { checkingAuthorization = false }
        }
    }

    val authorizationRevision = (activity as? MainActivity)?.trelloAuthorizationRevision ?: 0
    LaunchedEffect(authorizationRevision) {
        if (authorizationRevision > 0 && showConnectionDialog && api.hasAuthorization) checkTrelloAuthorization()
    }

    fun launchTrelloAuthorization(parentVerified: Boolean = false) {
        connectionError = null
        trelloBoards = emptyList(); selectedBoardId = ""
        authorizationStarted = true
        authorizationExpired = false
        if (kioskPolicy.isDeviceOwner && kioskPolicy.mode() == KioskMode.STUDY) {
            kioskPolicy.pause(15, activity, source = context.getString(R.string.source_trello_auth), parentVerified = parentVerified)
            connectionError = context.getString(R.string.trello_temp_open_auth_hint)
        }
        if (BuildConfig.PLAY_DISTRIBUTION) {
            runCatching { api.openAuthorization() }.onFailure {
                authorizationStarted = api.hasAuthorization
                connectionError = context.getString(R.string.error_open_browser)
            }
        } else api.openAuthorization()
    }

    HomeTheme {
        if (showNameDialog) {
            Surface(Modifier.fillMaxSize()) {}
            if (showParentGuide) {
                ParentWelcomeGuide(finishLabel = stringResource(R.string.guide_start_setup)) {
                    profile.edit().putBoolean("parent_guide_seen", true).apply()
                    showParentGuide = false
                }
            } else NameDialog(
                onDemo = if (BuildConfig.PLAY_DISTRIBUTION) {
                    { PlayDemo.setEnabled(context, true); activity?.recreate() }
                } else null,
                onSaved = { name ->
                    profile.edit().putString("child_name", name).apply()
                    childName = name
                    showNameDialog = false
                    if (!connected) showConnectionDialog = true
                },
            )
            return@HomeTheme
        }
        if (showConnectionDialog) ConnectionDialog(
            expired = authorizationExpired,
            checkingAuthorization = checkingAuthorization,
            authorizationStarted = authorizationStarted,
            boards = trelloBoards,
            selectedBoardId = selectedBoardId,
            error = connectionError,
            onConnect = {
                if (BuildConfig.PLAY_DISTRIBUTION) showTrelloDisclosure = true
                else if (kioskPolicy.isDeviceOwner && kioskPolicy.mode() == KioskMode.STUDY && ParentTotpStore(context).configured) showTrelloVerification = true
                else launchTrelloAuthorization()
            },
            onCheck = { checkTrelloAuthorization() },
            onImportToken = if (BuildConfig.PLAY_DISTRIBUTION && !api.hasAuthorization) {
                { value ->
                    runCatching { api.importParentAuthorization(value) }
                        .onSuccess { checkTrelloAuthorization() }
                        .onFailure { connectionError = it.message ?: context.getString(R.string.error_save_auth_code) }
                }
            } else null,
            onDemo = if (BuildConfig.PLAY_DISTRIBUTION && !authorizationExpired && !checkingAuthorization) {
                { PlayDemo.setEnabled(context, true); activity?.recreate() }
            } else null,
            onSelectBoard = { selectedBoardId = it },
            onFinishSetup = {
                scope.launch {
                    runCatching { api.initialize(selectedBoardId) }
                        .onSuccess { connected = true; showConnectionDialog = false; authorizationExpired = false }
                        .onFailure { connectionError = it.message ?: context.getString(R.string.error_save_board_settings) }
                }
            },
        )
        if (showTrelloDisclosure) AlertDialog(
            onDismissRequest = { showTrelloDisclosure = false },
            title = { Text(stringResource(R.string.trello_disclosure_title)) },
            text = { Text(stringResource(R.string.trello_disclosure_body)) },
            confirmButton = {
                Button(onClick = { showTrelloDisclosure = false; launchTrelloAuthorization() }) { Text(stringResource(R.string.trello_disclosure_confirm)) }
            },
            dismissButton = { TextButton(onClick = { showTrelloDisclosure = false }) { Text(stringResource(R.string.cancel)) } },
        )
        if (showTrelloVerification) ParentCodeDialog(onDismiss = { showTrelloVerification = false }, onVerified = {
            showTrelloVerification = false
            launchTrelloAuthorization(parentVerified = true)
        })
        val activeTask = dayTasks.firstOrNull { it.id == selectedId }
        val detailTask = dayTasks.firstOrNull { it.id == detailTaskId }
        val selected = submissionTask ?: detailTask
        val pianoTaskId = detailTask?.takeIf { it.title.contains("钢琴") }?.id
        var pianoPractice by remember(pianoTaskId) {
            mutableStateOf(pianoTaskId?.let(pianoPracticeStore::status))
        }
        LaunchedEffect(pianoTaskId) {
            if (pianoTaskId == null) return@LaunchedEffect
            while (true) {
                pianoPractice = pianoPracticeStore.status(pianoTaskId)
                delay(1_000)
            }
        }
        HomeworkHome(
            slogan = if (demoMode) stringResource(R.string.demo_banner_slogan) else slogan,
            onExitDemo = if (demoMode && submittingTaskId == null) {
                { PlayDemo.setEnabled(context, false); activity?.recreate() }
            } else null,
            todayTasks = tasks,
            dayTasks = dayTasks,
            reviewTasks = tableTasks,
            reviewBindingId = tableBindingId,
            reviewAuthorizationRevision = authorizationRevision,
            detailTask = detailTask,
            submissionType = selected?.type,
            onCloseDetail = { detailTaskId = null },
            selectedDate = selectedDate,
            onSelectDate = { date ->
                detailTaskId = null
                selectedDate = date
                val scheduled = homeworkTableForDate(tableTasks, date)
                selectTask(scheduled.firstOrNull { it.status == TaskStatus.RUNNING } ?: scheduled.firstOrNull { !it.status.isSubmitted })
            },
            running = detailTask?.status == TaskStatus.RUNNING || (running && detailTask?.id == selectedId),
            taskElapsedSeconds = if (detailTask?.id == selectedId) taskElapsedSeconds else {
                detailTask?.startedAtEpochSeconds?.let { ((System.currentTimeMillis() / 1_000 - it).coerceAtLeast(0)).toInt() } ?: 0
            },
            activeElapsedSeconds = if (running && activeTask?.dueDate == LocalDate.now()) taskElapsedSeconds else 0,
            pianoPractice = pianoPractice,
            submitting = submittingTaskId != null,
            refreshing = refreshing,
            weekMarks = weekMarks,
            tableLoading = tableLoading,
            captureStatus = captureStatus,
            studyActivity = studyActivity,
            teacherConnection = teacherConnection,
            kioskMode = kioskMode,
            remoteNotice = remoteNotice,
            syncError = if (connected) connectionError ?: tableError else null,
            onRefresh = { refreshRequest++ },
            onParent = {
                context.startActivity(Intent(context, KioskSettingsActivity::class.java))
            },
            onStudyApps = {
                kioskPolicy.openStudyLauncher()
            },
            systemNonAllowedApps = systemNonAllowedApps,
            onBlockedApps = { systemNonAllowedApps = kioskPolicy.todayNonAllowedAppUsage(); showBlockedApps = true },
            onSelect = { task -> detailTaskId = task.id },
            vocabularyPhotoRequired = detailTask?.let(::vocabularyPhotoRequiredFor) == true,
            onOpenVocabulary = { task, words ->
                if (vocabularyPhotoRequiredFor(task)) {
                    openDictationPhoto(task)
                } else {
                    vocabulary.launch(VocabularyActivity.intent(context, task, words))
                }
            },
            onStart = start@{
                val task = detailTask ?: return@start
                val started = try { activityStore.start(task, System.currentTimeMillis() / 1_000) }
                catch (failure: Exception) { connectionError = failure.message; return@start }
                tableTasks = tableTasks.map { if (it.id == task.id) started else it }
                tableBindingId?.let { taskCache.saveTable(it, tableTasks) }
                tasks = tasks.map { if (it.id == task.id) started else it }
                taskCache.saveToday(tasks)
                weekTasks = if (weekTasks.any { it.id == task.id }) {
                    weekTasks.map { if (it.id == task.id) started else it }
                } else weekTasks + started
                taskCache.saveWeek(weekTasks)
                CompletionHistoryStore(context).noteTasks(listOf(started), selectedDate)
                selectTask(started)
                scope.launch {
                    runCatching { api.syncActivity() }.onSuccess { tableRefreshRequest++ }.onFailure { error ->
                        if (error is kotlinx.coroutines.CancellationException) throw error
                        reportSyncError(error, context.getString(R.string.error_start_saved_offline))
                    }
                }
                if (!demoMode) HomeworkReminderScheduler.taskStarted(context, task.id)
            },
            onPianoRecord = {
                pianoTaskId?.let { pianoPractice = pianoPracticeStore.record(it) }
            },
            onFinish = {
                val task = detailTask
                if (task != null && submittingTaskId == null && !retryingPendingSubmissions) {
                    if (hasPendingSubmission(task)) {
                        connectionError = context.getString(R.string.error_pending_sync_retry)
                        retryPendingSubmissions()
                    } else if (vocabularyPhotoRequiredFor(task)) {
                        openDictationPhoto(task)
                    } else {
                        openSubmission(task)
                    }
                }
            },
            onResubmit = { cardId ->
                if (submittingTaskId == null && !retryingPendingSubmissions) {
                    submittingTaskId = cardId
                    scope.launch {
                        try {
                            val correction = api.taskForCorrection(cardId)
                            check(correction.canCorrect) { context.getString(R.string.error_perfect_no_correction) }
                            check(!hasPendingSubmission(correction)) { context.getString(R.string.error_pending_sync_retry) }
                            tasks = listOf(correction) + tasks.filterNot { it.id == cardId }
                            taskCache.saveToday(tasks)
                            selectedDate = tableTasks.firstOrNull { it.id == cardId }?.dueDate ?: correction.dueDate
                            tableRefreshRequest++
                            selectTask(correction)
                            detailTaskId = correction.id
                            openSubmission(correction)
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            reportSyncError(error, context.getString(R.string.error_reopen_correction))
                        } finally {
                            submittingTaskId = null
                        }
                    }
                } else connectionError = context.getString(R.string.error_submitting_wait_correction)
            },
            onChoosePhoto = {
                selected?.let { current ->
                    showSubmissionChoice = false
                    Log.i("HomeworkSubmit", "photo_mode task=${current.id}")
                    pendingStore.remove(current.id)
                    pendingPhotos = emptyList()
                    pendingAudio = null
                    recordedAudioUri = null
                    launchPhotoCapture(current)
                }
            },
            onChooseAudio = {
                selected?.let { current ->
                    showSubmissionChoice = false
                    Log.i("HomeworkSubmit", "audio_mode task=${current.id}")
                    pendingStore.remove(current.id)
                    pendingPhotos = emptyList()
                    recordedAudioUri = null
                    pendingAudio = null
                    KioskPolicy(context).allowSystemRecorderForCapture()
                    runCatching {
                        // Acquire synchronously before the external Activity takes over.
                        (activity as? MainActivity)?.keepScreenOnForRecording()
                        recordAudio.launch(Intent(MediaStore.Audio.Media.RECORD_SOUND_ACTION))
                    }.onFailure {
                        (activity as? MainActivity)?.finishRecordingScreenProtection()
                        KioskPolicy(context).revokeSystemRecorderAccess()
                        connectionError = context.getString(R.string.error_open_recorder)
                    }
                }
            },
            onChooseText = {
                selected?.let { current ->
                    showSubmissionChoice = false
                    Log.i("HomeworkSubmit", "text_mode task=${current.id}")
                    pendingStore.remove(current.id)
                    submissionText = ""
                    showTextSubmission = true
                }
            },
            onSubmit = {
                val attachments = pendingPhotos + listOfNotNull(pendingAudio)
                val current = selected
                val elapsedSeconds = taskElapsedSeconds.takeIf { current?.id == selectedId } ?: 0
                if (attachments.isEmpty() || !connected || current == null) {
                    connectionError = context.getString(R.string.error_connect_trello_first)
                } else if (submittingTaskId == null) {
                    submittingTaskId = current.id
                    val pending = PendingSubmission(
                        taskId = current.id,
                        photoPaths = attachments.map(Uri::toString),
                        isOvertime = current.status == TaskStatus.OVERTIME,
                        isCorrection = current.submitsCorrection,
                        taskTitle = current.title,
                        photoNamePrefix = current.photoSubmissionNamePrefix(),
                        previewRequirements = previewRequirementsToSubmit(current),
                    )
                    pendingStore.add(pending)
                    scope.launch {
                        runCatching {
                            api.submit(current.id, attachments, pending.isOvertime, pending.submissionId, pending.isCorrection,
                                pending.photoNamePrefix, previewRequirements = pending.previewRequirements)
                        }
                            .onSuccess {
                                pendingStore.remove(current.id)
                                CompletionHistoryStore(context).noteTasks(listOf(current))
                                CompletionHistoryStore(context).recordCompletion(current.id, System.currentTimeMillis() / 1_000, current.dueDate.atTime(current.deadline).atZone(ZoneId.systemDefault()).toEpochSecond(), current.startedAtEpochSeconds, if (recordedAudioUri != null) recordedAudioElapsedSeconds else elapsedSeconds, recordedAudioUri)
                                advanceAfterCompletion(current.id, recordedAudioUri ?: attachments.first().toString())
                                val today = LocalDate.now()
                                val todayQueue = tasksDueOn(tasks, today)
                                celebration = CelebrationEvent(current.title, current.dueDate == today && todayQueue.isNotEmpty() && todayQueue.all { it.hasSubmittedOnce }, current.dueDate.isAfter(today), current.submitsCorrection)
                                refreshRequest++
                                showCameraConfirm = false; pendingPhotos = emptyList(); deletePendingHomeworkRecording(context, pendingAudio); pendingAudio = null; recordedAudioUri = null
                            }
                            .onFailure { error ->
                                showCameraConfirm = false; pendingPhotos = emptyList(); pendingAudio = null; recordedAudioUri = null
                                if (error is AuthorizationExpiredException) reportSyncError(error, "")
                                else connectionError = context.getString(R.string.error_attachment_sync_pending)
                            }
                        submittingTaskId = null
                        submissionTask = null
                    }
                }
            },
            showTextSubmission = showTextSubmission,
            submissionText = submissionText,
            onSubmissionTextChange = { submissionText = it },
            onSubmitText = {
                val current = selected
                val elapsedSeconds = taskElapsedSeconds.takeIf { current?.id == selectedId } ?: 0
                val text = submissionText.trim()
                if (!connected || current == null) {
                    connectionError = context.getString(R.string.error_connect_trello_first)
                } else if (text.isBlank()) {
                    connectionError = context.getString(R.string.error_enter_text_first)
                } else if (submittingTaskId == null) {
                    submittingTaskId = current.id
                    val pending = PendingSubmission(
                        taskId = current.id,
                        photoPaths = emptyList(),
                        isOvertime = current.status == TaskStatus.OVERTIME,
                        textContent = text,
                        isCorrection = current.submitsCorrection,
                        taskTitle = current.title,
                        previewRequirements = previewRequirementsToSubmit(current),
                    )
                    pendingStore.add(pending)
                    scope.launch {
                        runCatching {
                            api.submitText(current.id, text, current.submitsCorrection, pending.submissionId,
                                previewRequirements = pending.previewRequirements)
                        }
                            .onSuccess {
                                pendingStore.remove(current.id)
                                CompletionHistoryStore(context).noteTasks(listOf(current))
                                CompletionHistoryStore(context).recordCompletion(current.id, System.currentTimeMillis() / 1_000, current.dueDate.atTime(current.deadline).atZone(ZoneId.systemDefault()).toEpochSecond(), current.startedAtEpochSeconds, elapsedSeconds)
                                advanceAfterCompletion(current.id)
                                val today = LocalDate.now()
                                val todayQueue = tasksDueOn(tasks, today)
                                celebration = CelebrationEvent(current.title, current.dueDate == today && todayQueue.isNotEmpty() && todayQueue.all { it.hasSubmittedOnce }, current.dueDate.isAfter(today), current.submitsCorrection)
                                refreshRequest++
                                showTextSubmission = false; submissionText = ""
                            }
                            .onFailure { error ->
                                showTextSubmission = false; submissionText = ""
                                if (error is AuthorizationExpiredException) reportSyncError(error, "")
                                else connectionError = context.getString(R.string.error_text_sync_pending)
                            }
                        submittingTaskId = null
                        submissionTask = null
                    }
                }
            },
            showCameraConfirm = showCameraConfirm,
            photos = pendingPhotos,
            initialPhotoPreviewIndex = initialPhotoPreviewIndex,
            audioAttached = pendingAudio != null,
            showSubmissionChoice = showSubmissionChoice,
            onAddPhoto = {
                selected?.takeIf { pendingPhotos.size < MAX_HOMEWORK_PHOTOS && submittingTaskId == null }?.let { current ->
                    showCameraConfirm = false
                    launchPhotoCapture(current)
                }
            },
            onRetakePhoto = { index ->
                selected?.takeIf { index in pendingPhotos.indices && submittingTaskId == null }?.let { current ->
                    initialPhotoPreviewIndex = index
                    showCameraConfirm = false
                    launchPhotoCapture(current, index)
                }
            },
            onRemovePhoto = { index ->
                if (submittingTaskId == null) {
                    pendingPhotos.getOrNull(index)?.let { photo ->
                        pendingPhotos = pendingPhotos.filterIndexed { position, _ -> position != index }
                        deletePendingHomeworkPhoto(context, photo)
                        if (pendingPhotos.isEmpty()) {
                            showCameraConfirm = false
                            recoverPhotoCapture()
                        }
                    }
                }
            },
            onDismissSubmissionChoice = { showSubmissionChoice = false; submissionTask = null },
            onRetake = {
                if (submittingTaskId == null) {
                    submissionTask = null
                    showCameraConfirm = false
                    pendingPhotos.forEach { deletePendingHomeworkPhoto(context, it) }
                    pendingPhotos = emptyList()
                    retakePhotoIndex = null
                    deletePendingHomeworkRecording(context, pendingAudio)
                    pendingAudio = null
                    recordedAudioUri = null
                }
            },
            onDismissTextSubmission = { if (submittingTaskId == null) { showTextSubmission = false; submissionText = ""; submissionTask = null } },
        )
        celebration?.let { event -> CelebrationDialog(event.taskTitle, event.allTasksComplete, event.completedEarly, event.isCorrection) { celebration = null } }
        if (showBlockedApps) BlockedAppsDialog(systemNonAllowedApps) { showBlockedApps = false }
    }
}

@Composable
private fun CelebrationDialog(taskTitle: String, allTasksComplete: Boolean, completedEarly: Boolean, isCorrection: Boolean, onDismiss: () -> Unit) {
    val celebration = remember(taskTitle, allTasksComplete, completedEarly, isCorrection) {
        when (submissionCelebrationKind(isCorrection, completedEarly, allTasksComplete)) {
            SubmissionCelebrationKind.CORRECTION -> CelebrationVariant(R.string.celebrate_correction_headline, R.string.celebrate_correction_body, shortFanfare(523.25, 587.33, 659.25, 1_046.50), CelebrationVariants.first().colors)
            SubmissionCelebrationKind.EARLY -> CelebrationVariant(R.string.celebrate_early_headline, R.string.celebrate_early_body, AllDoneMelody, CelebrationVariants.first().colors)
            SubmissionCelebrationKind.ALL_DONE -> AllDoneCelebrationVariants.random()
            SubmissionCelebrationKind.NORMAL -> CelebrationVariants.random()
        }
    }
    LaunchedEffect(celebration) { CelebrationSound.play(celebration.melody) }
    val animation = rememberInfiniteTransition(label = "fireworks")
    val progress by animation.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1_500, easing = LinearEasing), RepeatMode.Restart),
        label = "firework progress",
    )
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = false)) {
        Surface(shape = RoundedCornerShape(if (allTasksComplete) 36.dp else 30.dp), color = Color(0xFF18264B), contentColor = Color.White, tonalElevation = 8.dp) {
            Box(
                modifier = Modifier.widthIn(min = if (allTasksComplete) 360.dp else 300.dp, max = if (allTasksComplete) 660.dp else 520.dp).padding(horizontal = if (allTasksComplete) 40.dp else 28.dp, vertical = if (allTasksComplete) 42.dp else 30.dp),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(Modifier.matchParentSize()) {
                    val positions = if (allTasksComplete) listOf(.12f to .23f, .38f to .13f, .72f to .2f, .88f to .5f, .24f to .67f) else listOf(.2f to .25f, .78f to .23f, .5f to .6f)
                    val bursts = positions.mapIndexed { index, (x, y) -> Triple(x, y, celebration.colors[index % celebration.colors.size]) }
                    bursts.forEachIndexed { burstIndex, (x, y, color) ->
                        val phase = (progress + burstIndex / 3f) % 1f
                        val centerX = size.width * x
                        val centerY = size.height * y
                        val radius = size.minDimension * (.05f + phase * .25f)
                        repeat(12) { index ->
                            val angle = index * (Math.PI * 2 / 12)
                            val start = radius * .25f
                            drawLine(
                                color = color.copy(alpha = 1f - phase),
                                start = androidx.compose.ui.geometry.Offset(centerX + cos(angle).toFloat() * start, centerY + sin(angle).toFloat() * start),
                                end = androidx.compose.ui.geometry.Offset(centerX + cos(angle).toFloat() * radius, centerY + sin(angle).toFloat() * radius),
                                strokeWidth = 5f,
                            )
                        }
                        drawCircle(color.copy(alpha = 1f - phase), radius = radius * .16f, center = androidx.compose.ui.geometry.Offset(centerX, centerY), style = Stroke(width = 3f))
                    }
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(if (allTasksComplete) "🏆" else "🎉", fontSize = if (allTasksComplete) 92.sp else 68.sp)
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(celebration.headlineRes), fontSize = if (allTasksComplete) 38.sp else 32.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(celebration.encouragementRes, taskTitle), fontSize = 18.sp, color = Color(0xFFE0E9FF), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(24.dp))
                    Button(onClick = onDismiss, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFFC857), contentColor = Ink)) { Text(stringResource(if (allTasksComplete) R.string.celebrate_btn_all_done else R.string.celebrate_btn_keep_going)) }
                }
            }
        }
    }
}

@Composable private fun ConnectionDialog(
    expired: Boolean, checkingAuthorization: Boolean, authorizationStarted: Boolean, boards: List<TrelloOption>, selectedBoardId: String, error: String?,
    onConnect: () -> Unit, onCheck: () -> Unit, onSelectBoard: (String) -> Unit,
    onImportToken: ((String) -> Unit)?, onDemo: (() -> Unit)?, onFinishSetup: () -> Unit,
) {
    val selectingBoard = boards.isNotEmpty()
    val importingToken = authorizationStarted && !selectingBoard && onImportToken != null
    var authorizationCode by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = {}, icon = { Text("🔗", fontSize = 38.sp) }, title = { Text(stringResource(if (expired) R.string.trello_dialog_expired_title else R.string.trello_dialog_connect_title)) }, text = {
        Column(Modifier.heightIn(max = 430.dp).verticalScroll(rememberScrollState())) {
            Text(stringResource(when {
                expired && !selectingBoard -> R.string.trello_dialog_expired_body
                !authorizationStarted -> R.string.trello_dialog_connect_body
                selectingBoard -> R.string.trello_dialog_select_board_body
                importingToken -> R.string.trello_dialog_import_browser_body
                BuildConfig.PLAY_DISTRIBUTION -> R.string.trello_dialog_play_continue_body
                else -> R.string.trello_dialog_browser_return_body
            }))
            if (importingToken) {
                Text(stringResource(R.string.trello_dialog_import_token_hint))
                OutlinedTextField(
                    value = authorizationCode,
                    onValueChange = { authorizationCode = it.take(256) },
                    label = { Text(stringResource(R.string.trello_dialog_token_label)) },
                    singleLine = true,
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Password),
                )
            }
            if (selectingBoard) boards.forEach { item -> Row(Modifier.fillMaxWidth().clickable { onSelectBoard(item.id) }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) { RadioButton(selectedBoardId == item.id, { onSelectBoard(item.id) }); Text(item.name) } }
            if (error != null) { Spacer(Modifier.height(10.dp)); Text(error, color = MaterialTheme.colorScheme.error) }
        }
    }, confirmButton = { Button(
        enabled = !checkingAuthorization && (!selectingBoard || selectedBoardId.isNotEmpty()) &&
            (!importingToken || authorizationCode.isNotBlank()),
        onClick = when {
            !authorizationStarted -> onConnect
            selectingBoard -> onFinishSetup
            importingToken -> { { onImportToken?.invoke(authorizationCode); authorizationCode = "" } }
            else -> onCheck
        },
    ) { Text(stringResource(when { checkingAuthorization -> R.string.trello_dialog_restoring; !authorizationStarted -> R.string.trello_dialog_authorize; selectingBoard -> R.string.trello_dialog_bind_board; else -> R.string.continue_label })) } },
        dismissButton = {
            when {
                authorizationStarted && !selectingBoard -> TextButton(onClick = onConnect, enabled = !checkingAuthorization) { Text(stringResource(R.string.trello_dialog_reauthorize)) }
                onDemo != null && !selectingBoard -> TextButton(onClick = onDemo) { Text(stringResource(R.string.try_demo)) }
            }
        },
    )
}

@Composable
private fun NameDialog(onDemo: (() -> Unit)?, onSaved: (String) -> Unit) {
    var draft by remember { mutableStateOf("") }
    val context = androidx.compose.ui.platform.LocalContext.current
    AlertDialog(
        onDismissRequest = {},
        icon = { Text("👋", fontSize = 42.sp) },
        title = { Text(stringResource(R.string.name_dialog_title)) },
        text = {
            Column {
                OutlinedTextField(
                    value = draft, onValueChange = { draft = it.take(12) }, singleLine = true,
                    label = { Text(stringResource(if (BuildConfig.PLAY_DISTRIBUTION) R.string.name_dialog_nickname else R.string.name_dialog_your_name)) },
                )
                if (BuildConfig.PLAY_DISTRIBUTION) TextButton(onClick = { openPlayPrivacyPolicy(context) }) { Text(stringResource(R.string.privacy_policy)) }
            }
        },
        confirmButton = { Button(enabled = draft.isNotBlank(), onClick = { onSaved(draft.trim()) }) { Text(stringResource(R.string.name_dialog_start)) } },
        dismissButton = { onDemo?.let { TextButton(onClick = it) { Text(stringResource(R.string.try_demo)) } } },
    )
}

internal fun openPlayPrivacyPolicy(context: Context) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PlayDemo.PRIVACY_URL))) }
}

private data class CachedHomeworkReview(val updatedAtMillis: Long?, val content: HomeworkReviewContent)

@Composable
private fun HomeworkHome(slogan: String, onExitDemo: (() -> Unit)?, todayTasks: List<HomeworkTask>, dayTasks: List<HomeworkTask>, reviewTasks: List<HomeworkTask>, reviewBindingId: String?, reviewAuthorizationRevision: Int, detailTask: HomeworkTask?, submissionType: HomeworkTaskType?, onCloseDetail: () -> Unit, selectedDate: LocalDate, onSelectDate: (LocalDate) -> Unit, running: Boolean, taskElapsedSeconds: Int, activeElapsedSeconds: Int, pianoPractice: PianoPracticeStatus?, submitting: Boolean, refreshing: Boolean, weekMarks: List<Pair<LocalDate, DayMark>>, tableLoading: Boolean, captureStatus: CaptureStatus?, studyActivity: StudyActivity, systemNonAllowedApps: List<SystemAppUsage>, teacherConnection: TeacherConnectionSnapshot, kioskMode: KioskMode, remoteNotice: RemoteNotice?, syncError: String?, onRefresh: () -> Unit, onParent: () -> Unit, onStudyApps: () -> Unit, onBlockedApps: () -> Unit, onSelect: (HomeworkTask) -> Unit, vocabularyPhotoRequired: Boolean, onOpenVocabulary: (HomeworkTask, List<String>) -> Unit, onStart: () -> Unit, onPianoRecord: () -> Unit, onFinish: () -> Unit, onResubmit: (String) -> Unit, onChoosePhoto: () -> Unit, onChooseAudio: () -> Unit, onChooseText: () -> Unit, onSubmit: () -> Unit, showCameraConfirm: Boolean, photos: List<Uri>, initialPhotoPreviewIndex: Int, audioAttached: Boolean, showSubmissionChoice: Boolean, showTextSubmission: Boolean, submissionText: String, onSubmissionTextChange: (String) -> Unit, onSubmitText: () -> Unit, onAddPhoto: () -> Unit, onRetakePhoto: (Int) -> Unit, onRemovePhoto: (Int) -> Unit, onDismissSubmissionChoice: () -> Unit, onRetake: () -> Unit, onDismissTextSubmission: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val reviewApi = remember(context) { HomeworkApi(context) }
    val reviewCache = remember(context, reviewBindingId, reviewAuthorizationRevision) {
        mutableStateMapOf<String, CachedHomeworkReview>()
    }
    var reviewTask by remember(reviewCache) { mutableStateOf<HomeworkTask?>(null) }
    val openReviewTask = reviewTask?.let { opened ->
        reviewTasks.firstOrNull { it.id == opened.id } ?: opened
    }
    val reviewTarget = openReviewTask ?: detailTask
    val reviewTargetId = reviewTarget?.id
    val reviewRevision = reviewTarget?.trelloLastActivityAtMillis
    var reviewRefresh by remember(reviewTargetId, reviewCache) { mutableIntStateOf(0) }
    var reviewLoading by remember(reviewTargetId, reviewRevision, reviewCache) { mutableStateOf(false) }
    var reviewError by remember(reviewTargetId, reviewRevision, reviewCache) { mutableStateOf<String?>(null) }

    // The detail page and its review dialog share one load for the current card.
    LaunchedEffect(reviewCache, reviewTargetId, reviewRevision, reviewRefresh) {
        val id = reviewTargetId ?: return@LaunchedEffect
        if (reviewBindingId == null) return@LaunchedEffect
        val cached = reviewCache[id]
        if (reviewRefresh == 0 && cached != null && cached.updatedAtMillis == reviewRevision) return@LaunchedEffect
        reviewLoading = true
        reviewError = null
        try {
            reviewCache[id] = CachedHomeworkReview(reviewRevision, reviewApi.reviews(id))
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            reviewError = failure.message ?: context.getString(R.string.error_review_load_failed)
        } finally {
            reviewLoading = false
        }
    }

    val reviewSyncError = reviewError?.let { stringResource(R.string.error_review_sync_retry) }
    val today = LocalDate.now()
    val weekBadges = remember(weekMarks, reviewTasks, todayTasks, activeElapsedSeconds, today) {
        weekMarks.map { (date, mark) ->
            val dateTasks = homeworkTableForDate(reviewTasks, date).ifEmpty {
                if (date == today) tasksDueOn(todayTasks, today) else emptyList()
            }
            date to calendarDayBadge(
                date = date,
                today = today,
                dayTasks = dateTasks,
                fallbackMark = mark,
                activeElapsedSeconds = if (date == today) activeElapsedSeconds else 0,
            )
        }
    }
    val showReview: (HomeworkTask) -> Unit = { reviewTask = it }
    Box(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .systemBarsPadding()
            .padding(24.dp),
    ) {
        Column(Modifier.fillMaxSize()) {
            Header(
                slogan, refreshing, captureStatus, studyActivity, systemNonAllowedApps, teacherConnection, kioskMode,
                onRefresh = {
                    if (reviewError != null) reviewRefresh++
                    onRefresh()
                },
                onParent = onParent,
                onExitDemo = onExitDemo,
                onStudyApps = onStudyApps,
                onBlockedApps = onBlockedApps,
            )
            reviewSyncError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (remoteNotice != null) {
                Spacer(Modifier.height(14.dp))
                RemoteNoticeCard(remoteNotice)
            }
            Spacer(Modifier.height(14.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                WeekCalendar(
                    weekBadges,
                    selectedDate = selectedDate,
                    onSelectDate = onSelectDate,
                    modifier = Modifier.weight(1f),
                )
                if (!BuildConfig.PLAY_DISTRIBUTION) HeadPosePanel(
                    available = detailTask == null && reviewTask == null && !showSubmissionChoice && !showCameraConfirm && !showTextSubmission,
                    modifier = Modifier.width(172.dp),
                )
            }
            Spacer(Modifier.height(14.dp))
            if (tableLoading && dayTasks.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            } else if (dayTasks.isEmpty() && selectedDate.isAfter(LocalDate.now())) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    val dateText = selectedDate.format(DateTimeFormatter.ofPattern(stringResource(R.string.date_format_month_day), AppLocaleManager.getEffectiveLocale(context)))
                    Text(stringResource(R.string.future_date_no_tasks, dateText), fontSize = 24.sp)
                }
            } else if (dayTasks.isEmpty() && selectedDate == LocalDate.now()) {
                EmptyTaskState(Modifier.fillMaxSize())
            } else {
                HomeworkTable(Modifier.fillMaxWidth().weight(1f), dayTasks, selectedDate, onSelect)
            }
        }
        if (syncError != null) Surface(
            modifier = Modifier.align(Alignment.BottomEnd).widthIn(max = 420.dp),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
            tonalElevation = 5.dp,
            shadowElevation = 5.dp
        ) {
            Text(syncError, modifier = Modifier.padding(horizontal = 16.dp, vertical = 11.dp), fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
    detailTask?.let { task ->
        Dialog(
            onDismissRequest = onCloseDetail,
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Surface(
                modifier = Modifier.padding(16.dp).widthIn(max = 840.dp).fillMaxWidth().fillMaxHeight(.88f),
                shape = RoundedCornerShape(26.dp),
                color = MaterialTheme.colorScheme.surface,
            ) {
                Column(Modifier.padding(12.dp)) {
                    TextButton(onClick = onCloseDetail, modifier = Modifier.align(Alignment.End)) { Text(stringResource(R.string.close)) }
                    task.requirements?.let { requirements ->
                        HomeworkRequirement(task.id, requirements, modifier = Modifier.padding(bottom = 10.dp))
                    }
                    CurrentTask(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        task = task,
                        running = running,
                        elapsedSeconds = taskElapsedSeconds,
                        pianoPractice = pianoPractice,
                        submitting = submitting,
                        onStart = { onStart(); if (task.isCorrection) showReview(task) },
                        onPianoRecord = onPianoRecord,
                        onFinish = onFinish,
                        hasReview = task.canOpenReview(reviewCache[task.id]?.content?.reviews?.isNotEmpty() == true),
                        onReview = { showReview(task) },
                        vocabularyPhotoRequired = vocabularyPhotoRequired,
                        onOpenVocabulary = onOpenVocabulary,
                    )
                    (syncError ?: reviewSyncError)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            }
        }
    }
    openReviewTask?.let { currentTask ->
        HomeworkReviewDialog(
            task = currentTask,
            content = reviewCache[currentTask.id]?.content,
            reviewLoading = reviewLoading,
            reviewError = reviewError,
            refreshing = refreshing,
            submitting = submitting,
            onRefreshReview = { reviewRefresh++ },
            onDismiss = { reviewTask = null },
            onSubmitCorrection = {
                reviewTask = null
                onResubmit(currentTask.id)
            },
        )
    }
    if (showSubmissionChoice) AlertDialog(
        onDismissRequest = onDismissSubmissionChoice,
        title = { Text(stringResource(if (submissionType == HomeworkTaskType.PREVIEW) R.string.submit_preview_title else R.string.submit_how_title)) },
        text = {
            Column {
                Text(stringResource(if (PlayDemo.enabled(context)) R.string.submit_how_demo_desc else R.string.submit_how_trello_desc))
                TextButton(onClick = onChooseText) { Text(stringResource(R.string.submit_option_text)) }
            }
        },
        confirmButton = { Button(onClick = onChoosePhoto) { Icon(Icons.Outlined.CameraAlt, null); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.submit_option_photo)) } },
        dismissButton = { OutlinedButton(onClick = onChooseAudio) { Text(stringResource(R.string.submit_option_audio)) } },
    )
    if (showCameraConfirm && !audioAttached) HomeworkPhotoPreviewDialog(
        photos = photos,
        initialPage = initialPhotoPreviewIndex,
        maxPhotos = MAX_HOMEWORK_PHOTOS,
        submitting = submitting,
        onRetakePhoto = onRetakePhoto,
        onRemovePhoto = onRemovePhoto,
        onAddPhoto = onAddPhoto,
        onSubmit = onSubmit,
        onCancel = onRetake,
    )
    if (showCameraConfirm && audioAttached) AlertDialog(
        onDismissRequest = { if (!submitting) onRetake() },
        icon = { Text("🎙️", fontSize = 28.sp) },
        title = { Text(stringResource(R.string.submit_audio_title)) },
        text = {
            Text(stringResource(when {
                PlayDemo.enabled(context) -> R.string.submit_audio_demo_desc
                submitting -> R.string.submit_audio_uploading_desc
                else -> R.string.submit_audio_ready_desc
            }))
        },
        confirmButton = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(onClick = onSubmit, enabled = !submitting, modifier = Modifier.fillMaxWidth()) {
                    if (submitting) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.photo_preview_uploading)) } else Text(stringResource(R.string.submit_upload_and_complete))
                }
                OutlinedButton(onClick = onRetake, enabled = !submitting, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.back)) }
            }
        },
    )
    if (showTextSubmission) AlertDialog(
        onDismissRequest = onDismissTextSubmission,
        title = { Text(stringResource(if (submissionType == HomeworkTaskType.PREVIEW) R.string.submit_text_preview_title else R.string.submit_text_title)) },
        text = { OutlinedTextField(value = submissionText, onValueChange = onSubmissionTextChange, modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.submit_text_label)) }, placeholder = { Text(stringResource(R.string.submit_text_placeholder)) }, minLines = 4, enabled = !submitting) },
        confirmButton = { Button(onClick = onSubmitText, enabled = !submitting && submissionText.isNotBlank()) { Text(stringResource(if (submitting) R.string.submit_submitting else R.string.submit_and_complete)) } },
        dismissButton = { TextButton(onClick = onDismissTextSubmission, enabled = !submitting) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun RemoteNoticeCard(notice: RemoteNotice) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = Color(0xFFE8F0FF),
        contentColor = Ink,
    ) {
        Row(Modifier.padding(horizontal = 18.dp, vertical = 14.dp), verticalAlignment = Alignment.Top) {
            Text("📩", fontSize = 24.sp)
            Spacer(Modifier.width(12.dp))
            Column {
                Text(notice.title, fontSize = 17.sp, fontWeight = FontWeight.Medium)
                if (notice.body.isNotBlank()) {
                    Spacer(Modifier.height(3.dp))
                    Text(notice.body, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable private fun WeekCalendar(week: List<Pair<LocalDate, CalendarDayBadge>>, selectedDate: LocalDate, onSelectDate: (LocalDate) -> Unit, modifier: Modifier = Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val locale = remember(context) { AppLocaleManager.getEffectiveLocale(context) }
    val today = LocalDate.now()
    val currentOnSelectDate by rememberUpdatedState(onSelectDate)
    val startFormat = DateTimeFormatter.ofPattern(stringResource(R.string.date_format_year_month_day), locale)
    val endFormat = DateTimeFormatter.ofPattern(stringResource(R.string.date_format_month_day), locale)
    Column(modifier) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text("${calendarWeekStart(selectedDate).format(startFormat)} — ${calendarWeekStart(selectedDate).plusDays(6).format(endFormat)}", fontSize = 13.sp)
        TextButton(onClick = { onSelectDate(today) }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) { Text(stringResource(R.string.calendar_back_to_today)) }
    }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Sky)
        .pointerInput(selectedDate) {
            var distance = 0f
            detectHorizontalDragGestures(
                onDragStart = { distance = 0f },
                onDragCancel = { distance = 0f },
                onDragEnd = {
                    calendarSwipeDate(selectedDate, distance, 48.dp.toPx())?.let(currentOnSelectDate)
                },
                onHorizontalDrag = { change, amount -> change.consume(); distance += amount },
            )
        }.padding(horizontal = 8.dp, vertical = 8.dp)) {
        week.forEach { (date, badge) ->
            val isToday = date == today
            val isSelected = date == selectedDate
            Column(
                Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).then(if (isSelected) Modifier.background(Primary) else Modifier).clickable { onSelectDate(date) }.padding(vertical = 7.dp, horizontal = 2.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(date.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, locale), fontSize = 11.sp, color = if (isSelected) Color.White else if (isToday) Primary else MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Medium)
                    Text(stringResource(R.string.calendar_day_of_month, date.dayOfMonth), fontSize = 13.sp, color = if (isSelected) Color.White else Ink, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(3.dp))
                Box(Modifier.size(34.dp), contentAlignment = Alignment.Center) {
                    when (badge) {
                        CalendarDayBadge.Flower -> CalendarGoldenFlowerBadge(selected = isSelected)
                        CalendarDayBadge.Black -> Text("🖤", fontSize = 23.sp)
                        is CalendarDayBadge.WorkProgress -> CalendarWorkProgressRing(
                            badge = badge,
                            selected = isSelected,
                        )
                        is CalendarDayBadge.FlowerProgress -> CalendarFlowerProgressBadge(
                            badge = badge,
                            selected = isSelected,
                        )
                        CalendarDayBadge.None -> Text("·", fontSize = 26.sp, color = if (isSelected) Color.White else Color(0xFF8BA0AA))
                    }
                }
            }
        }
    }
}
}

@Composable private fun CalendarWorkProgressRing(badge: CalendarDayBadge.WorkProgress, selected: Boolean) {
    val track = if (selected) Color.White.copy(alpha = .28f) else Color(0xFFD2E0EE)
    val arcColor = if (selected) Color.White else Primary
    val fill = if (selected) Color.White.copy(alpha = .12f) else Color.White.copy(alpha = .78f)
    val textColor = if (selected) Color.White else Ink
    Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = 3.2.dp.toPx()
            val inset = stroke / 2f
            val arcSize = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke)
            drawCircle(fill, radius = (size.minDimension - stroke * 2f) / 2f)
            drawArc(track, -90f, 360f, false, topLeft = Offset(inset, inset), size = arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
            val sweep = (badge.progress.coerceIn(0f, 1f) * 360f).takeIf { it > 0f } ?: 0f
            if (sweep > 0f) {
                drawArc(arcColor, -90f, sweep, false, topLeft = Offset(inset, inset), size = arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
            }
        }
        Text("${badge.completedCount}/${badge.totalCount}", fontSize = 9.sp, fontWeight = FontWeight.Bold, color = textColor, maxLines = 1)
    }
}

@Composable private fun CalendarFlowerProgressBadge(badge: CalendarDayBadge.FlowerProgress, selected: Boolean) {
    val track = when {
        selected -> Color.White.copy(alpha = .30f)
        badge.hasCorrection -> Color(0xFFF6DEC0)
        else -> Color(0xFFF5D5E2)
    }
    val arcColor = when {
        selected -> Color.White
        badge.hasCorrection -> Color(0xFFE58A2E)
        else -> Color(0xFFE75A8B)
    }
    Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = 3.dp.toPx()
            val inset = stroke / 2f
            val arcSize = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke)
            drawArc(track, -90f, 360f, false, topLeft = Offset(inset, inset), size = arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
            val sweep = (badge.progress.coerceIn(0f, 1f) * 360f).takeIf { it > 0f } ?: 0f
            if (sweep > 0f) {
                drawArc(arcColor, -90f, sweep, false, topLeft = Offset(inset, inset), size = arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
            }
        }
        Text("🌸", fontSize = 17.sp)
    }
}

@Composable private fun CalendarGoldenFlowerBadge(selected: Boolean) {
    Box(Modifier.size(34.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val rimStroke = 2.2.dp.toPx()
            val discRadius = (size.minDimension - rimStroke * 2f) / 2f - 1.dp.toPx()
            // Soft outer halo so the gold medallion glows gently on both light and blue pills.
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color(0xFFFFE57F).copy(alpha = if (selected) 0.45f else 0.50f),
                        Color.Transparent,
                    ),
                    center = center,
                    radius = size.minDimension / 2f,
                ),
                radius = size.minDimension / 2f,
                center = center,
            )
            // Warm champagne-to-honey gold medallion disc.
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFFFFFCEB), Color(0xFFFFE082), Color(0xFFF5B928)),
                    center = Offset(center.x - discRadius * 0.25f, center.y - discRadius * 0.25f),
                    radius = discRadius * 1.35f,
                ),
                radius = discRadius,
                center = center,
            )
            // Metallic gold rim.
            drawCircle(
                brush = Brush.linearGradient(
                    colors = listOf(Color(0xFFFFF1A8), Color(0xFFE5A400), Color(0xFFFFD54F), Color(0xFFC98200)),
                    start = Offset(0f, 0f),
                    end = Offset(size.width, size.height),
                ),
                radius = discRadius,
                center = center,
                style = Stroke(width = rimStroke),
            )
            // Tiny 4-point sparkles on the rim for a celebratory "all cleared" finish.
            fun drawSparkle(cx: Float, cy: Float, r: Float, color: Color) {
                val inner = r * 0.32f
                val path = Path().apply {
                    moveTo(cx, cy - r)
                    lineTo(cx + inner, cy - inner)
                    lineTo(cx + r, cy)
                    lineTo(cx + inner, cy + inner)
                    lineTo(cx, cy + r)
                    lineTo(cx - inner, cy + inner)
                    lineTo(cx - r, cy)
                    lineTo(cx - inner, cy - inner)
                    close()
                }
                drawPath(path, color = color)
            }
            drawSparkle(size.width * 0.84f, size.height * 0.18f, 3.6.dp.toPx(), Color(0xFFFFF8D6))
            drawSparkle(size.width * 0.17f, size.height * 0.80f, 2.4.dp.toPx(), Color(0xFFFFE57F))
        }
        Text("🌸", fontSize = 18.sp)
    }
}

@Composable
private fun LocalRecordingButton(localUri: String) {
    val context = androidx.compose.ui.platform.LocalContext.current
    TextButton(
        onClick = {
            // Opening the recorder rather than ACTION_VIEW avoids an app picker.
            // localUri identifies the recording retained by the system recorder.
            KioskPolicy(context).allowSystemRecorderForCapture()
            runCatching {
                val recorderPackage = context.packageManager.resolveActivity(
                    Intent(MediaStore.Audio.Media.RECORD_SOUND_ACTION),
                    PackageManager.MATCH_DEFAULT_ONLY,
                )?.activityInfo?.packageName ?: error("未找到系统录音机")
                context.startActivity(context.packageManager.getLaunchIntentForPackage(recorderPackage) ?: error("无法打开系统录音机"))
            }.onFailure { KioskPolicy(context).revokeSystemRecorderAccess() }
        },
        contentPadding = PaddingValues(top = 5.dp, bottom = 0.dp),
    ) {
        Text(stringResource(R.string.view_in_recorder))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable internal fun PhotoViewer(urls: List<String>, api: HomeworkApi, onDismiss: () -> Unit) {
    if (urls.isEmpty()) return
    val pagerState = rememberPagerState(pageCount = { urls.size })
    val scope = rememberCoroutineScope()
    // Key transforms by page so buttons can switch even while zoomed and the
    // next image always starts at its original size.
    var scale by remember(pagerState.currentPage) { mutableFloatStateOf(1f) }
    var offset by remember(pagerState.currentPage) { mutableStateOf(Offset.Zero) }
    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        val newScale = (scale * zoomChange).coerceIn(1f, 4f)
        if (newScale == 1f) offset = Offset.Zero
        else offset += panChange
        scale = newScale
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize().padding(24.dp), shape = RoundedCornerShape(24.dp), color = Color.Black) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.photo_preview_counter, pagerState.currentPage + 1, urls.size), modifier = Modifier.weight(1f), color = Color.White)
                    TextButton(onClick = onDismiss, colors = ButtonDefaults.textButtonColors(contentColor = Color.White)) { Text(stringResource(R.string.close)) }
                }
                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    userScrollEnabled = scale <= 1f,
                ) { page ->
                    val url = urls[page]
                    val state by produceState(PhotoLoadState(), url) {
                        value = PhotoLoadState()
                        value = PhotoLoadState(api.loadPhoto(url), finished = true)
                    }
                    Box(Modifier.fillMaxSize().clip(androidx.compose.ui.graphics.RectangleShape).padding(horizontal = 16.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
                        state.bitmap?.let {
                            Image(
                                it.asImageBitmap(),
                                stringResource(R.string.photo_viewer_image_desc, page + 1, urls.size),
                                Modifier.fillMaxSize()
                                    .transformable(transformState, canPan = { scale > 1f }, enabled = page == pagerState.currentPage)
                                    .graphicsLayer {
                                        scaleX = if (page == pagerState.currentPage) scale else 1f
                                        scaleY = scaleX
                                        translationX = if (page == pagerState.currentPage) offset.x else 0f
                                        translationY = if (page == pagerState.currentPage) offset.y else 0f
                                    },
                                contentScale = ContentScale.Fit,
                            )
                        }
                        if (!state.finished) CircularProgressIndicator(color = Color.White)
                        else if (state.bitmap == null) Text(stringResource(R.string.photo_viewer_load_failed), color = Color.White)
                    }
                }
                if (urls.size > 1) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        TextButton(
                            onClick = { scope.launch { pagerState.scrollToPage(pagerState.currentPage - 1) } },
                            enabled = pagerState.currentPage > 0 && !pagerState.isScrollInProgress,
                            colors = ButtonDefaults.textButtonColors(contentColor = Color.White, disabledContentColor = Color.Gray),
                        ) { Text(stringResource(R.string.photo_preview_prev)) }
                        TextButton(
                            onClick = { scope.launch { pagerState.scrollToPage(pagerState.currentPage + 1) } },
                            enabled = pagerState.currentPage < urls.lastIndex && !pagerState.isScrollInProgress,
                            colors = ButtonDefaults.textButtonColors(contentColor = Color.White, disabledContentColor = Color.Gray),
                        ) { Text(stringResource(R.string.photo_preview_next)) }
                    }
                }
                Text(
                    stringResource(if (urls.size > 1) R.string.photo_viewer_hint_multi else R.string.photo_viewer_hint_single),
                    modifier = Modifier.align(Alignment.CenterHorizontally).padding(horizontal = 12.dp, vertical = 12.dp),
                    color = Color.White,
                    fontSize = 13.sp,
                )
            }
        }
    }
}

@Composable private fun WeeklyReportCard(report: WeeklyReport) {
    val avg = report.avgEarlyMinutes
    Surface(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), color = if (report.reward) Sun else Leaf, contentColor = Ink) {
        Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
            Text(stringResource(R.string.weekly_report_title), fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(4.dp))
            Text(
                when {
                    avg == null -> stringResource(R.string.weekly_report_empty)
                    avg >= 0 -> stringResource(R.string.weekly_report_early, avg.roundToInt())
                    else -> stringResource(R.string.weekly_report_late, (-avg).roundToInt())
                },
                fontSize = 17.sp,
                fontWeight = FontWeight.Medium,
            )
            if (report.reward) {
                Spacer(Modifier.height(4.dp))
                Text(stringResource(R.string.weekly_report_reward), fontSize = 15.sp, color = Color(0xFF24733A), fontWeight = FontWeight.Medium)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable private fun Header(slogan: String, refreshing: Boolean, captureStatus: CaptureStatus?, studyActivity: StudyActivity, systemNonAllowedApps: List<SystemAppUsage>, teacherConnection: TeacherConnectionSnapshot, kioskMode: KioskMode, onRefresh: () -> Unit, onParent: () -> Unit, onExitDemo: (() -> Unit)?, onStudyApps: () -> Unit, onBlockedApps: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).combinedClickable(onClick = {}, onLongClick = onParent)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.header_today_homework), fontSize = if (BuildConfig.PLAY_DISTRIBUTION) 25.sp else 30.sp, fontWeight = FontWeight.Medium)
                if (!BuildConfig.PLAY_DISTRIBUTION) {
                    Spacer(Modifier.width(8.dp))
                    TeacherConnectionIcon(teacherConnection)
                }
            }
            Text(slogan, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (BuildConfig.PLAY_DISTRIBUTION) {
                if (onExitDemo != null) TextButton(onClick = onExitDemo) { Text(stringResource(R.string.header_exit_demo)) }
                IconButton(onClick = onParent) { Icon(Icons.Outlined.Settings, stringResource(R.string.parent_settings_title)) }
                IconButton(onClick = onRefresh, enabled = !refreshing) { Icon(Icons.Outlined.Refresh, stringResource(R.string.refresh)) }
                return@Row
            }
            val isStudyMode = kioskMode == KioskMode.STUDY
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = if (isStudyMode) Leaf else MaterialTheme.colorScheme.secondaryContainer,
                contentColor = if (isStudyMode) Color(0xFF24733A) else MaterialTheme.colorScheme.onSecondaryContainer,
            ) {
                Row(Modifier.padding(horizontal = 13.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (isStudyMode) Icons.Outlined.Lock else Icons.Outlined.LockOpen, null, modifier = Modifier.size(19.dp)); Spacer(Modifier.width(6.dp)); Text(stringResource(if (isStudyMode) R.string.kiosk_mode_study else R.string.kiosk_mode_normal), fontWeight = FontWeight.Medium)
                }
            }
            FilledTonalButton(onClick = onStudyApps, shape = RoundedCornerShape(18.dp), contentPadding = PaddingValues(horizontal = 13.dp, vertical = 9.dp)) {
                Icon(Icons.Outlined.Apps, null, modifier = Modifier.size(19.dp)); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.tool_study_apps))
            }
            FilledTonalButton(onClick = onRefresh, enabled = !refreshing, shape = RoundedCornerShape(18.dp), contentPadding = PaddingValues(horizontal = 13.dp, vertical = 9.dp)) {
                Icon(Icons.Outlined.Refresh, null, modifier = Modifier.size(19.dp)); Spacer(Modifier.width(6.dp)); Text(stringResource(if (refreshing) R.string.refreshing else R.string.refresh))
            }
            StudyActivityBadges(studyActivity, systemNonAllowedApps, onBlockedApps)
            CaptureStatusBadge(captureStatus)
        }
    }
}

@Composable private fun TeacherConnectionIcon(connection: TeacherConnectionSnapshot) {
    val (icon, tint, descRes) = when (connection.status) {
        "已连接" -> Triple(Icons.Outlined.CloudDone, Color(0xFF24733A), R.string.teacher_icon_connected)
        "正在连接" -> Triple(Icons.Outlined.CloudSync, Color(0xFF765B11), R.string.teacher_icon_connecting)
        else -> Triple(Icons.Outlined.CloudOff, MaterialTheme.colorScheme.error, R.string.teacher_icon_disconnected)
    }
    Icon(icon, stringResource(descRes), modifier = Modifier.size(24.dp), tint = tint)
}

@Composable private fun StudyActivityBadges(activity: StudyActivity, systemNonAllowedApps: List<SystemAppUsage>, onBlockedApps: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    if (activity.switches > 0) MetricBadge(stringResource(R.string.badge_app_switches, activity.switches))
    val totalSeconds = systemNonAllowedApps.sumOf { it.foregroundSeconds }
    if (totalSeconds > 0) MetricBadge(stringResource(R.string.badge_blocked_apps, formatStudyDuration(context, totalSeconds)), onClick = onBlockedApps)
}

@Composable private fun MetricBadge(label: String, onClick: (() -> Unit)? = null) {
    Surface(modifier = if (onClick == null) Modifier else Modifier.clickable(onClick = onClick), shape = RoundedCornerShape(18.dp), color = Sun, contentColor = Color(0xFF765B11)) {
        Text(label, modifier = Modifier.padding(horizontal = 13.dp, vertical = 9.dp), fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable private fun BlockedAppsDialog(apps: List<SystemAppUsage>, onDismiss: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.blocked_apps_title)) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.blocked_apps_subtitle), color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(12.dp))
                if (apps.isEmpty()) {
                    Text(stringResource(R.string.blocked_apps_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                apps.forEach { usage ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(usage.label, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                            Text(formatStudyDuration(context, usage.foregroundSeconds), color = Color(0xFF765B11), fontWeight = FontWeight.Medium)
                        }
                        mergeDisplayedUsagePeriods(usage.periods).forEach { period ->
                            Text(
                                "${formatUsageTime(period.startedAtMillis)}–${formatUsageTime(period.endedAtMillis)}",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 13.sp,
                                modifier = Modifier.padding(top = 3.dp),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.got_it)) } },
    )
}

private fun formatUsageTime(millis: Long): String = DateTimeFormatter.ofPattern("HH:mm")
    .withZone(ZoneId.systemDefault())
    .format(Instant.ofEpochMilli(millis))

/** The UI shows minutes, so coalesce event fragments that visually touch. */
private fun mergeDisplayedUsagePeriods(periods: List<SystemUsagePeriod>): List<SystemUsagePeriod> {
    val merged = ArrayList<SystemUsagePeriod>()
    periods.sortedBy { it.startedAtMillis }.forEach { period ->
        val previous = merged.lastOrNull()
        if (previous != null && period.startedAtMillis - previous.endedAtMillis <= 60_000L) {
            merged[merged.lastIndex] = previous.copy(endedAtMillis = maxOf(previous.endedAtMillis, period.endedAtMillis))
        } else {
            merged += period
        }
    }
    return merged
}

private fun formatStudyDuration(context: Context, seconds: Long): String {
    val minutes = seconds / 60
    val remainder = seconds % 60
    return when {
        minutes > 0 && remainder > 0 -> context.getString(R.string.duration_min_sec, minutes, remainder)
        minutes > 0 -> context.getString(R.string.duration_min, minutes)
        else -> context.getString(R.string.duration_sec, remainder)
    }
}

@Composable private fun CaptureStatusBadge(status: CaptureStatus?) {
    if (status == null) return
    val context = androidx.compose.ui.platform.LocalContext.current
    val label = status.label(context)
    val color = if (status.active) Color(0xFFFFE9EE) else Sun
    val content = if (status.active) Color(0xFFB3264A) else Color(0xFF765B11)
    Surface(shape = RoundedCornerShape(18.dp), color = color, contentColor = content) {
        Text(label, modifier = Modifier.padding(horizontal = 13.dp, vertical = 9.dp), fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable private fun EmptyTaskState(modifier: Modifier) {
    Box(modifier.clip(RoundedCornerShape(26.dp)).background(Leaf), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) { Text("🎉", fontSize = 58.sp); Spacer(Modifier.height(12.dp)); Text(stringResource(R.string.empty_today_title), fontSize = 26.sp, fontWeight = FontWeight.Medium); Text(stringResource(R.string.empty_today_desc), color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@Composable private fun CompletedTask(modifier: Modifier, task: HomeworkTask, hasReview: Boolean, onReview: () -> Unit, submitting: Boolean, onSubmitAgain: () -> Unit, onOpenVocabulary: (HomeworkTask, List<String>) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val record = remember(task) { CompletionHistoryStore(context).day(task.dueDate).firstOrNull { it.taskId == task.id } }
    val completedAt = task.completedAtEpochSeconds ?: record?.completedAtEpochSeconds
    val startedAt = task.startedAtEpochSeconds ?: record?.startedAtEpochSeconds
    val duration = record?.durationSeconds ?: if (completedAt != null && startedAt != null) {
        (completedAt - startedAt).coerceAtLeast(0).toInt()
    } else null
    val photos = task.photoUrls.ifEmpty { record?.photoUrls.orEmpty() }
    val audio = task.localAudioUri ?: record?.localAudioUri
    var showPhotos by remember(task.id) { mutableStateOf(false) }
    Column(
        modifier.clip(RoundedCornerShape(26.dp)).background(Leaf).padding(18.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (task.subject != "作业") Text(task.subject, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TaskStatusPill(task.status)
            }
            Text(stringResource(R.string.deadline_time_format, task.deadline.format(DateTimeFormatter.ofPattern("HH:mm"))), fontSize = 18.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        HomeworkTaskTitle(task, fontSize = 30.sp, fontWeight = FontWeight.Medium)
        task.gradeResult?.let { HomeworkGradeBadge(it) }
        HomeworkDescription(task)
        startedAt?.let { Text(stringResource(R.string.task_started_time, homeworkTimeLabel(it))) }
        completedAt?.let { Text(stringResource(R.string.task_completed_time, homeworkTimeLabel(it)), color = Color(0xFF24733A)) }
        duration?.let { Text(stringResource(R.string.task_actual_duration, elapsedLabel(it))) }
        if (photos.isNotEmpty()) {
            FilledTonalButton(onClick = { showPhotos = true }) {
                Icon(Icons.Outlined.CameraAlt, null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.task_view_photos, photos.size))
            }
        }
        if (hasReview) OutlinedButton(onClick = onReview) { Text(stringResource(R.string.task_view_review)) }
        FilledTonalButton(onClick = onSubmitAgain, enabled = !submitting) {
            Icon(Icons.Outlined.CameraAlt, null)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.task_submit_again))
        }
        HomeworkLinkButton(task, onOpenVocabulary)
        PdfAttachmentButtons(task)
        audio?.let { LocalRecordingButton(it) }
    }
    if (showPhotos) PhotoViewer(photos, HomeworkApi(context)) { showPhotos = false }
}

@Composable private fun HomeworkLinkButton(
    task: HomeworkTask,
    onOpenVocabulary: (HomeworkTask, List<String>) -> Unit,
    enabled: Boolean = true,
    vocabularyPhotoRequired: Boolean = false,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val words = remember(task.type, task.task, task.link, task.description) { HomeworkTaskDetails.vocabularyWords(task) }
    val vocabularyLabel = stringResource(if (task.status.isSubmitted) R.string.task_reopen_vocab else R.string.task_open_vocab)
    if (words.isNotEmpty()) {
        FilledTonalButton(onClick = { onOpenVocabulary(task, words) }, enabled = enabled) {
            Text(when {
                task.type == HomeworkTaskType.ENGLISH_READING -> stringResource(R.string.vocab_title_read_words)
                vocabularyPhotoRequired -> stringResource(R.string.task_photo_dictation)
                else -> vocabularyLabel
            })
        }
        return
    }
    if (task.type == HomeworkTaskType.WORD_MEMORIZATION) {
        Text(stringResource(R.string.task_vocab_list_missing), color = MaterialTheme.colorScheme.error)
        return
    }
    if (task.type == HomeworkTaskType.ENGLISH_READING && HomeworkTaskDetails.readingText(task.description) != null) {
        FilledTonalButton(onClick = { ReadingActivity.open(context, task) }, enabled = enabled) {
            Text(stringResource(R.string.task_open_english_reading))
        }
        return
    }
    task.link?.takeIf(HomeworkLinks::isWebUrl)?.let { link ->
        FilledTonalButton(onClick = {
            GameActivity.openHomeworkLink(context, link)
        }, enabled = enabled) {
            Text(when (task.type) {
                HomeworkTaskType.WORD_MEMORIZATION -> vocabularyLabel
                HomeworkTaskType.ENGLISH_READING -> stringResource(R.string.task_open_english_reading)
                else -> stringResource(R.string.task_open_link)
            })
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable private fun CurrentTask(modifier: Modifier, task: HomeworkTask, running: Boolean, elapsedSeconds: Int, pianoPractice: PianoPracticeStatus?, submitting: Boolean, onStart: () -> Unit, onPianoRecord: () -> Unit, onFinish: () -> Unit, hasReview: Boolean, onReview: () -> Unit, vocabularyPhotoRequired: Boolean, onOpenVocabulary: (HomeworkTask, List<String>) -> Unit) {
    if (task.status.isSubmitted) {
        CompletedTask(modifier, task, hasReview, onReview, submitting, onFinish, onOpenVocabulary)
        return
    }
    val overdue = task.status == TaskStatus.OVERTIME
    Column(modifier.clip(RoundedCornerShape(26.dp)).background(if (overdue) OverdueSurface else Sun).padding(18.dp), horizontalAlignment = Alignment.Start) {
        // Keep the existing home shell and actions; arithmetic owns only the detail area.
        if (task.type == HomeworkTaskType.ARITHMETIC && (running || task.startedAtEpochSeconds != null)) {
            ArithmeticTaskContent(Modifier.fillMaxWidth().weight(1f), task, elapsedSeconds, overdue)
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                androidx.compose.foundation.layout.FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (task.subject != "作业") AssistChip(onClick = {}, label = { Text(task.subject) })
                    TaskStatusPill(task.status)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(stringResource(R.string.deadline_time_format, task.deadline.format(DateTimeFormatter.ofPattern("HH:mm"))), fontSize = 18.sp, fontWeight = FontWeight.Bold,
                        color = if (overdue) OverdueInk else MaterialTheme.colorScheme.onSurfaceVariant)
                    if (running) Text(stringResource(R.string.elapsed_time_format, elapsedLabel(elapsedSeconds)), fontSize = 18.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.height(10.dp))
            // Only the details scroll; the primary actions always retain their own height.
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.Start) {
                HomeworkTaskTitle(task, fontSize = 30.sp, fontWeight = FontWeight.Medium)
                task.gradeResult?.let { HomeworkGradeBadge(it) }
                if (overdue) Text(stringResource(R.string.task_overdue_hint), color = OverdueInk, fontWeight = FontWeight.Medium)
                if (task.canCorrect) Text(stringResource(R.string.task_correction_hint), color = MaterialTheme.colorScheme.primary)
                task.startedAtEpochSeconds?.let { Text(stringResource(R.string.task_started_time, homeworkTimeLabel(it)), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp) }
                Spacer(Modifier.height(12.dp))
                HomeworkDescription(task)
                if (task.type == HomeworkTaskType.ARITHMETIC) {
                    Text(stringResource(R.string.task_arithmetic_preview, arithmeticQuestions(task.task).size), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        androidx.compose.foundation.layout.FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.Start),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (!task.isCorrection || task.canCorrect) Button(onClick = onStart, enabled = !task.status.isSubmitted && !submitting && !running) { Text(stringResource(if (running) R.string.status_running else if (task.canCorrect) R.string.task_start_correction else R.string.task_start)) }
            HomeworkLinkButton(task, onOpenVocabulary, enabled = !submitting, vocabularyPhotoRequired = vocabularyPhotoRequired)
            PdfAttachmentButtons(task)
            if (pianoPractice != null) {
                FilledTonalButton(onClick = onPianoRecord, enabled = pianoPractice.cooldownSeconds == 0 && !task.status.isSubmitted && !submitting) {
                    Text(if (pianoPractice.cooldownSeconds > 0) stringResource(R.string.piano_cooldown_format, pianoPractice.count, pianoPractice.cooldownSeconds) else stringResource(R.string.piano_record_format, pianoPractice.count))
                }
            }
            if (hasReview) OutlinedButton(onClick = onReview) { Text(stringResource(R.string.task_view_review)) }
            if (!vocabularyPhotoRequired && (!task.isCorrection || task.canCorrect)) FilledTonalButton(onClick = onFinish, enabled = !submitting) {
                Icon(Icons.Outlined.CameraAlt, null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(when {
                    task.canCorrect -> R.string.task_submit_correction
                    task.type == HomeworkTaskType.PREVIEW -> R.string.submit_preview_title
                    else -> R.string.task_finish_submit
                }))
            }
        }
    }
}

@Composable internal fun TaskStatusPill(status: TaskStatus) {
    val (labelRes, surface, content) = when (status) {
        TaskStatus.OVERTIME -> Triple(R.string.pill_overdue, OverdueSurface, OverdueInk)
        TaskStatus.RUNNING -> Triple(R.string.status_running, Color(0xFFFFF3CE), Ink)
        TaskStatus.COMPLETED -> Triple(R.string.pill_completed, Leaf, Color(0xFF24733A))
        TaskStatus.CORRECTED -> Triple(R.string.pill_corrected, Leaf, Color(0xFF24733A))
        TaskStatus.TODO -> Triple(R.string.status_todo, TodoSurface, Primary)
        TaskStatus.NEEDS_CORRECTION -> Triple(R.string.pill_needs_correction, Color(0xFFFFF3CE), Ink)
    }
    Surface(shape = RoundedCornerShape(10.dp), color = surface, contentColor = content) {
        Text(stringResource(labelRes), modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp), fontSize = 11.sp, fontWeight = FontWeight.Medium)
    }
}
