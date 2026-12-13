package com.homeworkbuddy

import android.app.Activity
import android.app.ActivityManager
import android.app.ActivityOptions
import android.app.AlarmManager
import android.app.AppOpsManager
import android.app.PendingIntent
import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.os.BatteryManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.Process
import android.os.UserManager
import android.util.Log
import android.provider.MediaStore
import android.provider.Settings
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

class HomeworkDeviceAdminReceiver : DeviceAdminReceiver()

enum class KioskMode { STUDY, NORMAL }

data class LaunchableApp(val packageName: String, val label: String)
data class SystemUsagePeriod(val startedAtMillis: Long, val endedAtMillis: Long)
data class SystemAppUsage(
    val packageName: String,
    val label: String,
    val foregroundSeconds: Long,
    val periods: List<SystemUsagePeriod>,
)

/** A foreground app as seen by the study-time tracker. */
data class ForegroundApp(val packageName: String, val launchable: Boolean, val allowed: Boolean)

class KioskPolicy(private val context: Context) {
    private val prefs = context.getSharedPreferences("kiosk_policy", Context.MODE_PRIVATE)
    private val dpm = context.getSystemService(DevicePolicyManager::class.java)
    private val admin = ComponentName(context, HomeworkDeviceAdminReceiver::class.java)

    val isDeviceOwner: Boolean get() = !BuildConfig.PLAY_DISTRIBUTION && dpm.isDeviceOwnerApp(context.packageName)
    val startMinutes: Int get() = prefs.getInt("start_minutes", 17 * 60)
    val endMinutes: Int get() = prefs.getInt("end_minutes", 21 * 60 + 30)
    /** A temporary parent override keeps the device in its ordinary mode. */
    val temporaryOpenUntil: Long get() = prefs.getLong("normal_override_until", prefs.getLong("paused_until", 0L))
    /** Kept for the existing remote-tool response contract. */
    val pausedUntil: Long get() = temporaryOpenUntil
    private val forcedStudyUntil: Long get() = prefs.getLong("study_override_until", prefs.getLong("guarded_until", 0L))
    val studyPackages: Set<String> get() = prefs.getStringSet("study_packages", prefs.getStringSet("approved_packages", emptySet()))?.toSet().orEmpty() + LEARNING_BROWSER_PACKAGE
    private val temporaryPackages: Set<String> get() = prefs.getStringSet("temporary_packages", emptySet())?.toSet().orEmpty()
    val isExternalForegroundAllowed: Boolean get() = prefs.getBoolean("external_foreground_allowed", false)

    /** The child may choose a comfortable level, but never silence learning prompts. */
    val minimumStudyVolume: Int
        get() = (maxMediaVolume * STUDY_VOLUME_MIN_FRACTION).toInt().coerceAtLeast(1)
    val maximumStudyVolume: Int
        get() = maxMediaVolume
    val currentStudyVolume: Int
        get() = prefs.getInt("study_media_volume", mediaVolume).coerceIn(minimumStudyVolume, maximumStudyVolume)

    fun studyVolumePercent(volume: Int = currentStudyVolume): Int =
        volume.coerceIn(0, maxMediaVolume) * 100 / maxMediaVolume.coerceAtLeast(1)

    private val audioManager: AudioManager
        get() = context.getSystemService(AudioManager::class.java)
    private val maxMediaVolume: Int
        get() = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    private val mediaVolume: Int
        get() = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)

    /** Sets the shared level and applies it immediately in either mode. */
    fun setStudyVolume(volume: Int): Int {
        val safeVolume = volume.coerceIn(minimumStudyVolume, maximumStudyVolume)
        prefs.edit().putInt("study_media_volume", safeVolume).apply()
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, safeVolume, 0)
        return safeVolume
    }

    /**
     * Allows volume changes in either mode, while restoring levels below the
     * audible minimum. Also remembers hardware-key adjustments for the shared UI.
     */
    fun enforceMediaVolume() {
        val actualVolume = mediaVolume
        val safeVolume = actualVolume.coerceIn(minimumStudyVolume, maximumStudyVolume)
        if (actualVolume != safeVolume) {
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, safeVolume, 0)
        }
        if (currentStudyVolume != safeVolume) {
            prefs.edit().putInt("study_media_volume", safeVolume).apply()
        }
    }

    fun mode(now: LocalDateTime = LocalDateTime.now()): KioskMode {
        if (BuildConfig.PLAY_DISTRIBUTION) return KioskMode.NORMAL
        if (System.currentTimeMillis() < temporaryOpenUntil) return KioskMode.NORMAL
        if (System.currentTimeMillis() < forcedStudyUntil) return KioskMode.STUDY
        val minute = now.hour * 60 + now.minute
        return if (minute in startMinutes until endMinutes) KioskMode.STUDY else KioskMode.NORMAL
    }

    /** Save the parent-selected period and enforce the resulting state now. */
    fun saveSchedule(start: Int, end: Int, activity: Activity? = null) {
        require(start in 0 until 24 * 60 && end in 0 until 24 * 60 && start < end)
        prefs.edit().putInt("start_minutes", start).putInt("end_minutes", end).apply()
        scheduleNextTransitions()
        // Merely scheduling the next alarm leaves a tablet unrestricted until
        // that alarm fires (often tomorrow when the start time has passed).
        // Re-evaluate immediately so a 10:00–21:30 choice protects the rest
        // of today as soon as the parent presses Save.
        applyForCurrentTime(activity, navigate = false)
    }

    fun setStudyAllowed(packageName: String, allowed: Boolean) {
        if (packageName == LEARNING_BROWSER_PACKAGE) return
        // A non-Chrome browser ignores the managed URL allowlist, so it must
        // never enter the study allowlist; study mode suspends it instead.
        if (allowed && packageName in nonLearningBrowserPackages()) return
        val updated = studyPackages.toMutableSet().apply { if (allowed) add(packageName) else remove(packageName) }
        prefs.edit().putStringSet("study_packages", updated).remove("approved_packages").apply()
        if (isDeviceOwner && mode() == KioskMode.STUDY) applyAllowlist(KioskMode.STUDY)
    }

    /**
     * Every installed browser except Chrome, detected through the standard
     * browsable-HTTPS handler query rather than a hardcoded package list.
     * Only Chrome honors the managed URLBlocklist/URLAllowlist keys, so study
     * mode treats these as non-allowed apps no matter what was checked.
     */
    fun nonLearningBrowserPackages(): Set<String> {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://browser.probe.invalid/"))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        return context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_ALL)
            .mapNotNullTo(HashSet()) { it.activityInfo?.packageName } - context.packageName - LEARNING_BROWSER_PACKAGE
    }

    fun launchableApps(): List<LaunchableApp> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_ALL)
            .mapNotNull { info ->
                val packageName = info.activityInfo?.packageName ?: return@mapNotNull null
                if (packageName == context.packageName) return@mapNotNull null
                LaunchableApp(packageName, info.loadLabel(context.packageManager).toString())
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
    }

    /** Usage access powers the study-time block screen; the parent grants it once in system settings. */
    fun hasUsageAccess(): Boolean {
        val appOps = context.getSystemService(AppOpsManager::class.java)
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    /**
     * Usage comes from Android's own UsageEvents database.  Unlike the daily
     * aggregate, events let us exclude time before and after the study schedule.
     */
    fun todayNonAllowedAppUsage(): List<SystemAppUsage> {
        if (!hasUsageAccess()) return emptyList()
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val startOfDay = today.atStartOfDay(zone).toInstant().toEpochMilli()
        val now = System.currentTimeMillis()
        val studyStart = today.atTime(LocalTime.of(startMinutes / 60, startMinutes % 60)).atZone(zone).toInstant().toEpochMilli()
        val studyEnd = today.atTime(LocalTime.of(endMinutes / 60, endMinutes % 60)).atZone(zone).toInstant().toEpochMilli()
        val launchable = launchableApps().associateBy { it.packageName }
        val periodsByPackage = HashMap<String, MutableList<SystemUsagePeriod>>()
        fun record(packageName: String?, from: Long, until: Long) {
            if (packageName == null || packageName !in launchable || packageName in studyPackages || packageName in temporaryPackages) return
            val startedAt = maxOf(from, studyStart)
            val endedAt = minOf(until, studyEnd)
            if (endedAt <= startedAt) return
            val periods = periodsByPackage.getOrPut(packageName) { ArrayList() }
            val previous = periods.lastOrNull()
            if (previous != null && startedAt - previous.endedAtMillis <= 1_000) {
                periods[periods.lastIndex] = previous.copy(endedAtMillis = maxOf(previous.endedAtMillis, endedAt))
            } else {
                periods += SystemUsagePeriod(startedAt, endedAt)
            }
        }
        val events = context.getSystemService(UsageStatsManager::class.java).queryEvents(startOfDay, now)
        val event = UsageEvents.Event()
        var foregroundPackage: String? = null
        var foregroundAt = startOfDay
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            when (event.eventType) {
                UsageEvents.Event.MOVE_TO_FOREGROUND, UsageEvents.Event.ACTIVITY_RESUMED -> {
                    if (foregroundPackage != event.packageName) {
                        record(foregroundPackage, foregroundAt, event.timeStamp)
                        foregroundPackage = event.packageName
                        foregroundAt = event.timeStamp
                    }
                }
                UsageEvents.Event.MOVE_TO_BACKGROUND, UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.ACTIVITY_STOPPED -> {
                    if (foregroundPackage == event.packageName) {
                        record(foregroundPackage, foregroundAt, event.timeStamp)
                        foregroundPackage = null
                    }
                }
            }
        }
        record(foregroundPackage, foregroundAt, now)
        return periodsByPackage.asSequence()
            .map { (packageName, periods) ->
                SystemAppUsage(
                    packageName = packageName,
                    label = launchable.getValue(packageName).label,
                    foregroundSeconds = periods.sumOf { (it.endedAtMillis - it.startedAtMillis) / 1_000 },
                    periods = periods,
                )
            }
            .filter { it.foregroundSeconds > 0 }
            .sortedByDescending { it.foregroundSeconds }
            .toList()
    }

    /**
     * The current foreground app. Our own package is included so returning to
     * 作业小伙伴 counts as an app switch; system components (launcher, dialogs)
     * stay excluded because they are not launchable.
     */
    fun foregroundApp(): ForegroundApp? {
        if (!hasUsageAccess()) return null
        val now = System.currentTimeMillis()
        val events = context.getSystemService(UsageStatsManager::class.java).queryEvents(now - FOREGROUND_WINDOW_MS, now)
        val event = UsageEvents.Event()
        var foreground: String? = null
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            @Suppress("DEPRECATION") // MOVE_TO_FOREGROUND is the only foreground event on API < 29
            if (event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND || event.eventType == UsageEvents.Event.ACTIVITY_RESUMED) {
                foreground = event.packageName
            }
        }
        val launchablePackages = launchablePackageNames()
        // A foreground event is emitted when an activity is opened, not every
        // second while it remains on screen. Fall back to UsageStats so a
        // child lingering in the same non-allowed app is still measured.
        val candidate = foreground?.takeIf {
            it == context.packageName || it in launchablePackages
        } ?: context.getSystemService(UsageStatsManager::class.java)
            .queryUsageStats(UsageStatsManager.INTERVAL_DAILY, now - USAGE_FALLBACK_WINDOW_MS, now)
            .asSequence()
            .filter { it.packageName == context.packageName || it.packageName in launchablePackages }
            .maxByOrNull { it.lastTimeUsed }
            ?.packageName
            ?: return null
        val launchable = candidate == context.packageName || candidate in launchablePackages
        val allowed = candidate == context.packageName || candidate in studyPackages || candidate in temporaryPackages
        return ForegroundApp(candidate, launchable = launchable, allowed = allowed)
    }

    /** The settings screen changes the allowlist rarely; cache the expensive package query. */
    private fun launchablePackageNames(): Set<String> {
        val now = System.currentTimeMillis()
        launchableCache?.takeIf { now - it.first < LAUNCHABLE_CACHE_MS }?.let { return it.second }
        val names = launchableApps().mapTo(HashSet()) { it.packageName }
        launchableCache = now to names
        return names
    }

    /**
     * A vendor escape put a non-allowed app in front.  Do not leave that app
     * underneath an explanatory overlay: return straight to the managed study
     * desktop, whose only launch targets are the allowlisted apps.
     */
    fun openStudyBlock(blockedPackage: String) {
        if (!isDeviceOwner || mode() != KioskMode.STUDY) return
        applyAllowlist(KioskMode.STUDY)
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        runCatching { launchFromBackground(intent, REQUEST_STUDY_BLOCK) }
            .onFailure { Log.w("StudyGuard", "Unable to return from blocked package $blockedPackage", it) }
    }

    fun applyForCurrentTime(activity: Activity? = null, navigate: Boolean = false) {
        if (!isDeviceOwner) return
        enforceMediaVolume()
        MediaVolumeService.start(context)
        enableStayAwakeWhilePluggedIn()
        val current = mode()
        if (current != KioskMode.STUDY) {
            StudySessionService.stop(context)
            // A broadcast receiver cannot call Activity.stopLockTask().  Bring
            // our already-allowlisted activity forward first so MainActivity
            // can finish the Lock Task session.  Releasing a restriction must
            // not choose a new app or desktop for the child.
            if (navigate && activity == null) {
                val releaseIntent = Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                launchFromBackground(releaseIntent, REQUEST_NORMAL_RELEASE)
            }
            releaseLockTask(activity)
            return
        }
        applyAllowlist(current)
        runCatching { StudySessionService.start(context) }
            .onFailure { Log.e("StudyGuard", "Unable to start study-mode guard", it) }
        // Package suspension is the durable boundary. Lock Task is retained
        // only as the study-time navigation UX: no system-home exit button,
        // while the app's own back/return paths remain available.
        activity?.let { startLockTaskSafely(it) }
        if (navigate) openMode(current)
    }

    fun enterStudy(activity: Activity? = null) {
        if (!isDeviceOwner) return
        // Scheduled alarms call this method.  They must respect an active
        // temporary opening instead of silently cancelling it.
        applyForCurrentTime(activity, navigate = true)
    }

    fun exitStudyMode(activity: Activity? = null) {
        if (!isDeviceOwner) return
        TemporaryOpenHistory(context).end(System.currentTimeMillis())
        prefs.edit().remove("normal_override_until").remove("paused_until").remove("study_override_until").remove("guarded_until").apply()
        StudySessionService.stop(context)
        releaseLockTask(activity)
    }

    /** Restore the ordinary tablet first, then drop the owner-only policies. */
    fun removeDeviceOwner(activity: Activity? = null): Boolean {
        if (!isDeviceOwner) return true
        exitStudyMode(activity)
        context.stopService(Intent(context, MediaVolumeService::class.java))
        if (context.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED) {
            Settings.Global.putInt(context.contentResolver, Settings.Global.STAY_ON_WHILE_PLUGGED_IN, 0)
        }
        // clearDeviceOwnerApp covers Android 13 and below; Android 14+ deprecates
        // it and expects owners to drop management via removeActiveAdmin instead.
        @Suppress("DEPRECATION")
        runCatching { dpm.clearDeviceOwnerApp(context.packageName) }
        runCatching { dpm.removeActiveAdmin(admin) }
        return !isDeviceOwner
    }

    fun openStudyLauncher() {
        // This is also the child's shortcut shelf outside study time.  Only
        // apply Lock Task restrictions while the study policy is active.
        // The HOME activity is disabled after a managed session ends, so an
        // explicit shortcut launch must enable it again first.
        setStudyLauncherEnabled(true)
        if (isDeviceOwner && mode() == KioskMode.STUDY) applyAllowlist(KioskMode.STUDY)
        context.startActivity(Intent(context, ChildLauncherActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
    }

    val isScreenshotSettingsAllowed: Boolean get() = prefs.getBoolean("screenshot_settings_allowed", false)

    /** Permit only the resolved system screen needed by our verified APK update. */
    fun allowAppUpdateScreen(intent: Intent) {
        if (!isDeviceOwner || mode() != KioskMode.STUDY) return
        val target = checkNotNull(context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)) {
            "无法找到系统更新安装页面"
        }.activityInfo
        check(target.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM != 0) {
            "更新必须使用系统安装页面"
        }
        val packageName = target.packageName
        val added = prefs.getStringSet("app_update_packages", emptySet()).orEmpty() + (setOf(packageName) - temporaryPackages)
        prefs.edit().putStringSet("app_update_packages", added)
            .putBoolean("external_foreground_allowed", true).apply()
        allowTemporarily(packageName)
    }

    fun revokeAppUpdateScreen() {
        if (!prefs.contains("app_update_packages")) return
        val added = prefs.getStringSet("app_update_packages", emptySet()).orEmpty()
        prefs.edit().putStringSet("temporary_packages", temporaryPackages - added)
            .remove("app_update_packages").putBoolean("external_foreground_allowed", false).apply()
        if (isDeviceOwner && mode() == KioskMode.STUDY) applyAllowlist(KioskMode.STUDY)
    }

    /** Parent-only permission setup must remain reachable during Lock Task. */
    fun allowScreenshotSettings(): Boolean {
        if (!isDeviceOwner || mode() != KioskMode.STUDY) return false
        val packageName = context.packageManager.resolveActivity(
            Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS), PackageManager.MATCH_DEFAULT_ONLY,
        )?.activityInfo?.packageName ?: return false
        prefs.edit().putBoolean("external_foreground_allowed", true)
            .putBoolean("screenshot_settings_allowed", true).apply()
        allowTemporarily(packageName)
        return true
    }

    fun revokeScreenshotSettings() {
        val packageName = context.packageManager.resolveActivity(
            Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS), PackageManager.MATCH_DEFAULT_ONLY,
        )?.activityInfo?.packageName ?: return
        prefs.edit().putStringSet("temporary_packages", temporaryPackages - packageName)
            .putBoolean("external_foreground_allowed", false).remove("screenshot_settings_allowed").apply()
        if (isDeviceOwner && mode() == KioskMode.STUDY) applyAllowlist(KioskMode.STUDY)
    }

    /** Allows the system recorder only while the child is recording homework. */
    fun allowSystemRecorderForCapture(): Boolean {
        if (!isDeviceOwner || mode() != KioskMode.STUDY) return false
        val packageName = context.packageManager.resolveActivity(
            Intent(MediaStore.Audio.Media.RECORD_SOUND_ACTION),
            PackageManager.MATCH_DEFAULT_ONLY,
        )?.activityInfo?.packageName ?: return false
        prefs.edit().putBoolean("external_foreground_allowed", true).apply()
        allowTemporarily(packageName)
        return true
    }

    fun revokeSystemRecorderAccess() {
        if (!isDeviceOwner) return
        val packageName = context.packageManager.resolveActivity(
            Intent(MediaStore.Audio.Media.RECORD_SOUND_ACTION),
            PackageManager.MATCH_DEFAULT_ONLY,
        )?.activityInfo?.packageName ?: return
        val updated = temporaryPackages - packageName
        prefs.edit().putStringSet("temporary_packages", updated).putBoolean("external_foreground_allowed", false).apply()
        if (mode() == KioskMode.STUDY) applyAllowlist(KioskMode.STUDY)
    }

    /** Temporarily permits the system audio player for a submitted voice attachment. */
    fun allowSystemAudioPlayback(): Boolean {
        if (!isDeviceOwner || mode() != KioskMode.STUDY) return false
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(android.net.Uri.parse("content://media/external/audio/media/0"), "audio/*")
        val packageName = context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName ?: return false
        prefs.edit().putBoolean("external_foreground_allowed", true).apply()
        allowTemporarily(packageName)
        return true
    }

    fun revokeSystemAudioPlaybackAccess() {
        if (!isDeviceOwner) return
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(android.net.Uri.parse("content://media/external/audio/media/0"), "audio/*")
        val packageName = context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName ?: return
        val updated = temporaryPackages - packageName
        prefs.edit().putStringSet("temporary_packages", updated).putBoolean("external_foreground_allowed", false).apply()
        if (mode() == KioskMode.STUDY) applyAllowlist(KioskMode.STUDY)
    }

    /** Reassert the selected app's allowlist entry immediately before launch. */
    fun prepareStudyAppLaunch(packageName: String) {
        if (isDeviceOwner && mode() == KioskMode.STUDY && packageName in studyPackages) {
            prefs.edit().putBoolean("external_foreground_allowed", true).apply()
            applyAllowlist(KioskMode.STUDY)
        }
    }

    /** Browser access lasts only for the homework link session. */
    fun allowLearningBrowser(packageName: String) {
        if (!isDeviceOwner || mode() != KioskMode.STUDY) return
        prefs.edit().putString("learning_browser_package", packageName)
            .putBoolean("external_foreground_allowed", true).apply()
        allowTemporarily(packageName)
    }

    fun revokeLearningBrowserAccess() {
        val packageName = prefs.getString("learning_browser_package", null) ?: return
        prefs.edit().remove("learning_browser_package")
            .putStringSet("temporary_packages", temporaryPackages - packageName)
            .putBoolean("external_foreground_allowed", false).apply()
        if (isDeviceOwner && mode() == KioskMode.STUDY) applyAllowlist(KioskMode.STUDY)
    }

    fun markManagedActivityForeground() {
        revokeLearningBrowserAccess()
        if (isExternalForegroundAllowed) {
            prefs.edit().putBoolean("external_foreground_allowed", false).apply()
        }
    }

    /** Activity changes inside this app are not study-mode escapes. */
    fun shouldRestoreStudyTask(): Boolean {
        val state = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(state)
        return shouldRestoreStudyTask(
            state.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND,
            isExternalForegroundAllowed, foregroundApp(), context.packageName,
        )
    }

    fun restoreManagedTask() {
        if (!isDeviceOwner || mode() != KioskMode.STUDY) return
        applyAllowlist(KioskMode.STUDY)
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        runCatching { launchFromBackground(intent, REQUEST_RESTORE_STUDY) }
            .onFailure { Log.w("StudyGuard", "Unable to restore the study task", it) }
    }

    /**
     * HyperOS ignores startActivity() and AppTask.moveToFront() from a
     * background service. A device-owner foreground service may launch through
     * an explicitly BAL-enabled PendingIntent.
     */
    private fun launchFromBackground(launchIntent: Intent, requestCode: Int) {
        // Background-activity-start options have two distinct owners.  Passing
        // the sender option to PendingIntent.getActivity() is rejected on
        // Android 16; it belongs exclusively to PendingIntent.send().
        val sendOptions = ActivityOptions.makeBasic().apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
            }
        }
        val pending = PendingIntent.getActivity(
            context,
            requestCode,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        runCatching {
            pending.send(context, 0, null, null, null, null, sendOptions.toBundle())
        }.onFailure {
            context.startActivity(launchIntent)
        }
    }

    /** Temporarily use ordinary mode while preserving an auditable daily count. */
    fun pause(minutes: Int, activity: Activity? = null, source: String = "家长设置", parentVerified: Boolean = false) {
        require(minutes > 0)
        check(!ParentTotpStore(context).configured || parentVerified) { "需要家长动态验证码才能临时开放" }
        val now = System.currentTimeMillis()
        val until = now + minutes * 60_000L
        TemporaryOpenHistory(context).start(now, until, source)
        prefs.edit()
            .putLong("normal_override_until", until)
            .remove("paused_until")
            .remove("study_override_until")
            .remove("guarded_until")
            .putInt(temporaryOpenCountKey(LocalDate.now()), temporaryOpenCountToday + 1)
            .apply()
        StudySessionService.stop(context)
        releaseLockTask(activity)
        scheduleNextTransitions()
    }

    /** Re-enter study mode until the end of the current calendar day. */
    fun guardFor(minutes: Int, activity: Activity? = null) {
        if (!isDeviceOwner) return
        TemporaryOpenHistory(context).end(System.currentTimeMillis())
        prefs.edit()
            .remove("normal_override_until")
            .remove("paused_until")
            .putLong("study_override_until", endOfTodayMillis())
            .remove("guarded_until")
            .apply()
        // Do not leave the parent settings activity visible as the locked
        // surface. HyperOS can close that window from its three-dot menu
        // before the managed home has taken over.
        applyForCurrentTime(activity, navigate = true)
        scheduleNextTransitions()
    }

    fun resume(activity: Activity? = null) {
        TemporaryOpenHistory(context).end(System.currentTimeMillis())
        prefs.edit().remove("normal_override_until").remove("paused_until").apply()
        applyForCurrentTime(activity, navigate = true)
    }

    fun scheduleNextTransitions() {
        val alarm = context.getSystemService(AlarmManager::class.java)
        scheduleAlarm(alarm, REQUEST_STUDY, nextOccurrence(startMinutes), ACTION_STUDY)
        scheduleAlarm(alarm, REQUEST_NORMAL, nextOccurrence(endMinutes), ACTION_NORMAL)
        if (temporaryOpenUntil > System.currentTimeMillis()) scheduleAlarm(alarm, REQUEST_RESUME, temporaryOpenUntil, ACTION_REEVALUATE)
        if (forcedStudyUntil > System.currentTimeMillis()) scheduleAlarm(alarm, REQUEST_RESUME, forcedStudyUntil, ACTION_REEVALUATE)
    }

    private fun scheduleAlarm(alarm: AlarmManager, requestCode: Int, at: Long, action: String) {
        val pending = PendingIntent.getBroadcast(
            context,
            requestCode,
            Intent(context, KioskScheduleReceiver::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        runCatching { alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending) }
            .recoverCatching { alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending) }
    }

    private fun nextOccurrence(minutes: Int): Long {
        val now = LocalDateTime.now()
        var target = LocalDate.now().atTime(LocalTime.of(minutes / 60, minutes % 60))
        if (!target.isAfter(now)) target = target.plusDays(1)
        return target.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }

    private fun endOfTodayMillis(): Long = LocalDate.now().plusDays(1)
        .atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()

    val temporaryOpenCountToday: Int
        get() = prefs.getInt(temporaryOpenCountKey(LocalDate.now()), 0)

    private fun temporaryOpenCountKey(date: LocalDate) = "temporary_open_count:$date"

    private fun applyAllowlist(mode: KioskMode) {
        applyBrowserRestrictions(mode == KioskMode.STUDY)
        if (mode == KioskMode.STUDY) {
            suspendNonAllowedApps()
            val lockTaskPackages = setOf(context.packageName) + studyPackages + temporaryPackages + studyInstallSystemPackages()
            runCatching { dpm.setLockTaskPackages(admin, lockTaskPackages.toTypedArray()) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                // Android requires HOME alongside NOTIFICATIONS. The package
                // allowlist still controls which apps can open in Lock Task.
                val features = DevicePolicyManager.LOCK_TASK_FEATURE_SYSTEM_INFO or
                    DevicePolicyManager.LOCK_TASK_FEATURE_HOME or
                    DevicePolicyManager.LOCK_TASK_FEATURE_NOTIFICATIONS
                runCatching { dpm.setLockTaskFeatures(admin, features) }
                    .onFailure { Log.w("StudyGuard", "Cannot apply study-mode notification policy", it) }
            }
        } else {
            unsuspendManagedApps()
        }
        if (mode == KioskMode.STUDY) {
            runCatching { dpm.clearUserRestriction(admin, UserManager.DISALLOW_CREATE_WINDOWS) }
            runCatching { dpm.clearUserRestriction(admin, UserManager.DISALLOW_ADJUST_VOLUME) }
            runCatching { dpm.setStatusBarDisabled(admin, false) }
            enforceMediaVolume()
        } else {
            runCatching { dpm.clearUserRestriction(admin, UserManager.DISALLOW_CREATE_WINDOWS) }
            runCatching { dpm.clearUserRestriction(admin, UserManager.DISALLOW_ADJUST_VOLUME) }
            runCatching { dpm.setStatusBarDisabled(admin, false) }
        }
    }

    /** Chrome domain filters include every subdomain; do not use a leading "*.". */
    private fun applyBrowserRestrictions(study: Boolean) {
        if (!isDeviceOwner) return
        val restrictions = Bundle(dpm.getApplicationRestrictions(admin, LEARNING_BROWSER_PACKAGE))
        val keys = listOf("URLBlocklist", "URLAllowlist")
        if (study) {
            if (!prefs.contains(BROWSER_RESTRICTIONS_BACKUP_KEY)) {
                val backup = JSONObject()
                keys.forEach { key ->
                    restrictions.getStringArray(key)?.let { backup.put(key, JSONArray(it.toList())) }
                }
                // Persist before changing device policy so a restart can still restore it.
                check(prefs.edit().putString(BROWSER_RESTRICTIONS_BACKUP_KEY, backup.toString()).commit())
            }
            if (restrictions.getStringArray("URLBlocklist")?.contentEquals(STUDY_URL_BLOCKLIST) == true &&
                restrictions.getStringArray("URLAllowlist")?.contentEquals(STUDY_URL_ALLOWLIST) == true) return
            restrictions.putStringArray("URLBlocklist", STUDY_URL_BLOCKLIST)
            restrictions.putStringArray("URLAllowlist", STUDY_URL_ALLOWLIST)
        } else {
            val saved = prefs.getString(BROWSER_RESTRICTIONS_BACKUP_KEY, null) ?: return
            val backup = JSONObject(saved)
            keys.forEach { key ->
                restrictions.remove(key)
                backup.optJSONArray(key)?.let { values ->
                    restrictions.putStringArray(key, Array(values.length()) { values.getString(it) })
                }
            }
        }
        // Preserve unrelated Chrome managed settings in both modes.
        dpm.setApplicationRestrictions(admin, LEARNING_BROWSER_PACKAGE, restrictions)
        if (!study) prefs.edit().remove(BROWSER_RESTRICTIONS_BACKUP_KEY).commit()
    }

    /**
     * Device-owner package suspension is enforced by Android before an app can
     * start, survives reboot, and does not require replacing the system home.
     */
    private fun suspendNonAllowedApps() {
        val previous = prefs.getStringSet(SUSPENDED_PACKAGES_KEY, emptySet()).orEmpty().toSet()
        val browsers = nonLearningBrowserPackages()
        if (studyPackages.any { it in browsers }) {
            prefs.edit().putStringSet("study_packages", studyPackages - browsers - LEARNING_BROWSER_PACKAGE).apply()
        }
        val alwaysAvailable = setOf(context.packageName) + studyPackages + temporaryPackages +
            studyInstallSystemPackages() + systemHomePackages() - browsers
        val plan = studySuspensionPlan(previous, launchableApps().mapTo(HashSet()) { it.packageName }, browsers, alwaysAvailable)

        // Never release the whole protected set while recomputing it: doing so
        // briefly lets a blocked app launch every time the guard retries.
        val resumed = if (plan.toResume.isEmpty()) emptySet() else {
            val failed = runCatching { dpm.setPackagesSuspended(admin, plan.toResume.toTypedArray(), false).toSet() }
                .getOrElse { error -> Log.w("StudyGuard", "Cannot restore newly allowed apps", error); plan.toResume }
            plan.toResume - failed
        }
        val failed = if (plan.toSuspend.isEmpty()) emptySet() else {
            runCatching { dpm.setPackagesSuspended(admin, plan.toSuspend.toTypedArray(), true).toSet() }
                .getOrElse { error -> Log.e("StudyGuard", "Cannot suspend blocked apps", error); plan.toSuspend }
        }
        if (failed.isNotEmpty()) Log.w("StudyGuard", "System refused to suspend: ${failed.sorted().joinToString()}")
        // Keep ownership of previously suspended packages even if a retry is
        // refused, so normal mode can still restore them later.
        val tracked = (previous - resumed) + (plan.toSuspend - failed)
        prefs.edit().putStringSet(SUSPENDED_PACKAGES_KEY, tracked).apply()
    }

    private fun unsuspendManagedApps(clearSaved: Boolean = true) {
        val packages = prefs.getStringSet(SUSPENDED_PACKAGES_KEY, emptySet()).orEmpty()
        if (packages.isNotEmpty()) {
            runCatching { dpm.setPackagesSuspended(admin, packages.toTypedArray(), false) }
        }
        if (clearSaved) prefs.edit().remove(SUSPENDED_PACKAGES_KEY).apply()
    }

    private fun systemHomePackages(): Set<String> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            .mapTo(HashSet()) { it.activityInfo.packageName }
    }

    /**
     * Device-wide setting equivalent to Android's “Stay awake while charging”.
     * Unlike FLAG_KEEP_SCREEN_ON, it applies on the system home and every app.
     */
    private fun enableStayAwakeWhilePluggedIn() {
        val plugTypes = BatteryManager.BATTERY_PLUGGED_AC or
            BatteryManager.BATTERY_PLUGGED_USB or
            BatteryManager.BATTERY_PLUGGED_WIRELESS
        if (context.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED) {
            Settings.Global.putInt(context.contentResolver, Settings.Global.STAY_ON_WHILE_PLUGGED_IN, plugTypes)
        }
    }

    private fun studyInstallSystemPackages(): Set<String> = INSTALL_SYSTEM_PACKAGES.filterTo(HashSet()) { packageName ->
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(packageName, 0)
            }
        }.isSuccess
    }

    private fun allowTemporarily(packageName: String) {
        prefs.edit().putStringSet("temporary_packages", temporaryPackages + packageName).apply()
        applyAllowlist(KioskMode.STUDY)
    }

    private fun configureAsHome() {
        setStudyLauncherEnabled(true)
        val filter = IntentFilter(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        runCatching { dpm.addPersistentPreferredActivity(admin, filter, ComponentName(context, ChildLauncherActivity::class.java)) }
    }

    private fun startLockTaskSafely(activity: Activity) {
        if (!dpm.isLockTaskPermitted(context.packageName)) return
        val state = context.getSystemService(ActivityManager::class.java).lockTaskModeState
        if (state == ActivityManager.LOCK_TASK_MODE_NONE) runCatching { activity.startLockTask() }
    }

    private fun releaseLockTask(activity: Activity?) {
        applyBrowserRestrictions(study = false)
        unsuspendManagedApps()
        prefs.edit().remove("temporary_packages").remove("external_foreground_allowed")
            .remove("learning_browser_package").apply()
        clearLegacyLockTask(activity)
    }

    /** Clears restrictions left behind by earlier Lock Task based versions. */
    private fun clearLegacyLockTask(activity: Activity?) {
        if (!isDeviceOwner) return
        runCatching { dpm.setLockTaskPackages(admin, emptyArray()) }
        runCatching { dpm.clearUserRestriction(admin, UserManager.DISALLOW_CREATE_WINDOWS) }
        runCatching { dpm.clearUserRestriction(admin, UserManager.DISALLOW_ADJUST_VOLUME) }
        runCatching { dpm.setStatusBarDisabled(admin, false) }
        // Lock-task features are policy state on MIUI too. Explicitly restore the
        // normal system navigation controls when study time ends; merely removing
        // the package allowlist can leave the bottom navigation area hidden.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val normalFeatures = DevicePolicyManager.LOCK_TASK_FEATURE_SYSTEM_INFO or
                DevicePolicyManager.LOCK_TASK_FEATURE_NOTIFICATIONS or
                DevicePolicyManager.LOCK_TASK_FEATURE_HOME or
                DevicePolicyManager.LOCK_TASK_FEATURE_OVERVIEW or
                DevicePolicyManager.LOCK_TASK_FEATURE_GLOBAL_ACTIONS or
                DevicePolicyManager.LOCK_TASK_FEATURE_KEYGUARD
            runCatching { dpm.setLockTaskFeatures(admin, normalFeatures) }
        }
        runCatching { dpm.clearPackagePersistentPreferredActivities(admin, context.packageName) }
        if (activity != null) runCatching { activity.stopLockTask() }
        setStudyLauncherEnabled(false)
    }

    private fun setStudyLauncherEnabled(enabled: Boolean) {
        val state = if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        context.packageManager.setComponentEnabledSetting(ComponentName(context, ChildLauncherActivity::class.java), state, PackageManager.DONT_KILL_APP)
    }

    private fun openMode(mode: KioskMode) {
        if (mode == KioskMode.STUDY) {
            val intent = Intent(context, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP,
            )
            // Schedule receivers run in the background. Use the same
            // BAL-enabled route as the recovery service so Android/HyperOS
            // does not silently refuse to show the managed home at 10:00.
            launchFromBackground(intent, REQUEST_OPEN_STUDY)
        }
    }

    private fun openSystemHome() {
        context.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    companion object {
        private val INSTALL_SYSTEM_PACKAGES = setOf(
            "com.miui.packageinstaller",
            "com.miui.securitycenter",
        )
        const val ACTION_STUDY = "com.homeworkbuddy.action.ENTER_STUDY"
        const val ACTION_NORMAL = "com.homeworkbuddy.action.ENTER_NORMAL"
        const val ACTION_REEVALUATE = "com.homeworkbuddy.action.REEVALUATE"
        /** Sent after an alarm transition so a foreground Activity can stop Lock Task. */
        const val ACTION_MODE_CHANGED = "com.homeworkbuddy.action.MODE_CHANGED"
        private const val REQUEST_STUDY = 1700
        private const val REQUEST_NORMAL = 2130
        private const val REQUEST_RESUME = 1515
        private const val REQUEST_RESTORE_STUDY = 7111
        private const val REQUEST_STUDY_BLOCK = 7112
        private const val REQUEST_OPEN_STUDY = 7113
        private const val REQUEST_NORMAL_RELEASE = 7114
        private const val FOREGROUND_WINDOW_MS = 3_000L
        private const val USAGE_FALLBACK_WINDOW_MS = 24 * 60 * 60 * 1_000L
        private const val LAUNCHABLE_CACHE_MS = 60_000L
        private const val STUDY_VOLUME_MIN_FRACTION = 0.30
        private const val SUSPENDED_PACKAGES_KEY = "study_suspended_packages"
        const val LEARNING_BROWSER_PACKAGE = "com.android.chrome"
        private val STUDY_URL_BLOCKLIST = arrayOf("*")
        /** Domains the app itself opens in Chrome: learning pages, Trello consent, and the Pgyer update page. */
        private val STUDY_URL_ALLOWLIST = HomeworkLinks.studyAllowedHosts.toTypedArray()
        private const val BROWSER_RESTRICTIONS_BACKUP_KEY = "study_browser_restrictions_backup"
        private var launchableCache: Pair<Long, Set<String>>? = null
    }
}

class KioskScheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val lock = context.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "homework:kiosk-transition")
        lock.acquire(30_000)
        try {
            val policy = KioskPolicy(context)
            when (intent.action) {
                KioskPolicy.ACTION_STUDY -> policy.enterStudy()
                KioskPolicy.ACTION_NORMAL -> policy.applyForCurrentTime(navigate = true)
                else -> policy.applyForCurrentTime(navigate = true)
            }
            policy.scheduleNextTransitions()
            context.sendBroadcast(Intent(KioskPolicy.ACTION_MODE_CHANGED).setPackage(context.packageName))
        } finally {
            if (lock.isHeld) lock.release()
        }
    }
}

class KioskSystemReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        KioskPolicy(context).apply {
            scheduleNextTransitions()
            if (isDeviceOwner) applyForCurrentTime(navigate = true)
        }
        HomeworkReminderScheduler.rescheduleFromPrefs(context)
        // A bound device should be reachable again after a reboot or an APK
        // update, not only after somebody opens the homework screen.
        if (TeacherDeviceStore.config(context) != null) {
            runCatching { TeacherConnectionService.connect(context) }
        }
    }
}

/** Opens the homework home after the child unlocks the tablet during study time. */
class KioskUnlockReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_USER_PRESENT) return
        val policy = KioskPolicy(context)
        if (policy.isDeviceOwner && policy.mode() == KioskMode.STUDY) {
            policy.applyForCurrentTime(navigate = true)
        }
    }
}

internal data class StudySuspensionPlan(val toSuspend: Set<String>, val toResume: Set<String>)

internal fun studySuspensionPlan(previous: Set<String>, launchable: Set<String>, browsers: Set<String>, allowed: Set<String>): StudySuspensionPlan {
    val toSuspend = (previous + launchable + browsers) - allowed + browsers
    return StudySuspensionPlan(toSuspend, previous - toSuspend)
}

/** A persistent study allowlist entry remains valid after launch flags expire. */
internal fun isAllowedExternalStudyApp(foreground: ForegroundApp?, managedPackage: String): Boolean =
    foreground != null && foreground.packageName != managedPackage && foreground.allowed && foreground.launchable

/** Use current process state; UsageStats may still name our app after Home. */
internal fun shouldRestoreStudyTask(
    appInForeground: Boolean,
    externalForegroundAllowed: Boolean,
    foreground: ForegroundApp?,
    managedPackage: String,
): Boolean = !appInForeground && !externalForegroundAllowed && !isAllowedExternalStudyApp(foreground, managedPackage)
