package com.homeworkbuddy

import android.app.Service
import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import androidx.core.content.ContextCompat

/**
 * Runs only during a managed study session. A dynamic USER_PRESENT receiver is
 * reliable on modern Android, unlike a manifest-only implicit receiver.
 */
class StudySessionService : Service() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocaleManager.wrapContext(newBase))
    }

    private val handler = Handler(Looper.getMainLooper())
    private var lastBlockedPackage: String? = null
    private var lastBlockedAt = 0L
    private var lastForegroundPackage: String? = null
    private val scheduleChecker = object : Runnable {
        override fun run() {
            val policy = KioskPolicy(this@StudySessionService)
            if (!policy.isDeviceOwner || policy.mode() != KioskMode.STUDY) {
                // MIUI can defer exact alarms by almost an hour. The foreground
                // service remains alive for the study session, so it is the
                // reliable final authority for leaving study mode on time.
                policy.applyForCurrentTime(navigate = true)
                stopSelf()
                return
            }
            val importance = getSystemService(ActivityManager::class.java)
                .runningAppProcesses
                ?.firstOrNull { it.pid == Process.myPid() }
                ?.importance
            // Resolve the actual foreground before restoring our task. An
            // allowlisted recorder/player remains valid after a transient launch
            // flag has been cleared by an activity or recording-result callback.
            val foreground = policy.foregroundApp()
            val isInteractive = getSystemService(PowerManager::class.java).isInteractive
            if (isInteractive && importance != null && importance > ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND &&
                !policy.isExternalForegroundAllowed && !RemotePhotoCoordinator.isCaptureInProgress &&
                !isAllowedExternalStudyApp(foreground, packageName)) {
                // HyperOS can close a locked task from its tablet window menu
                // while ActivityManager still reports LOCK_TASK_MODE_LOCKED.
                // The foreground service drops below foreground importance even
                // though the vendor leaves the lock-task state stuck at LOCKED.
                policy.restoreManagedTask()
            }
            // Track study-time app usage for the home-screen counters, and
            // cover any blocked app that Lock Task failed to contain (vendor
            // window-menu escapes). One UsageStats query feeds both.
            if (foreground?.launchable == true) {
                val store = StudyActivityStore(this@StudySessionService)
                if (foreground.packageName != lastForegroundPackage) {
                    if (lastForegroundPackage != null) store.noteSwitch()
                    lastForegroundPackage = foreground.packageName
                }
                if (!foreground.allowed) {
                    store.addBlockedSeconds(SCHEDULE_CHECK_INTERVAL_MS / 1_000)
                    val now = System.currentTimeMillis()
                    // Temporary access applies only to its allowlisted package.
                    // A stale camera/browser flag must not exempt other apps.
                    if (foreground.packageName != lastBlockedPackage || now - lastBlockedAt > BLOCK_THROTTLE_MS) {
                        lastBlockedPackage = foreground.packageName
                        lastBlockedAt = now
                        policy.openStudyBlock(foreground.packageName)
                    }
                }
            }
            handler.postDelayed(this, SCHEDULE_CHECK_INTERVAL_MS)
        }
    }

    private val unlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_USER_PRESENT) return
            val policy = KioskPolicy(this@StudySessionService)
            if (policy.isDeviceOwner && policy.mode() == KioskMode.STUDY) {
                policy.applyForCurrentTime(navigate = true)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        ContextCompat.registerReceiver(
            this,
            unlockReceiver,
            IntentFilter(Intent.ACTION_USER_PRESENT),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val policy = KioskPolicy(this)
        if (!policy.isDeviceOwner || policy.mode() != KioskMode.STUDY) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(HomeworkReminderReceiver.NOTIFICATION_ID, HomeworkReminderReceiver.foregroundNotification(this))
        handler.removeCallbacks(scheduleChecker)
        handler.post(scheduleChecker)
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(scheduleChecker)
        unregisterReceiver(unlockReceiver)
        stopForeground(STOP_FOREGROUND_DETACH)
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        // The MIUI tablet window menu's close button removes the foreground
        // task. During study time it must not expose the ordinary launcher.
        val policy = KioskPolicy(this)
        if (policy.isDeviceOwner && policy.mode() == KioskMode.STUDY) {
            policy.restoreManagedTask()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val SCHEDULE_CHECK_INTERVAL_MS = 1_000L
        private const val BLOCK_THROTTLE_MS = 3_000L

        fun start(context: Context) = ContextCompat.startForegroundService(
            context,
            Intent(context, StudySessionService::class.java),
        )

        fun stop(context: Context) {
            context.stopService(Intent(context, StudySessionService::class.java))
        }
    }
}
