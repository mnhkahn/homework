package com.homeworkbuddy

import android.app.Application
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

enum class UpdateStage { IDLE, CHECKING, DOWNLOADING, READY, FAILED }
data class UpdateState(val stage: UpdateStage = UpdateStage.IDLE, val version: String = "", val progress: Float = 0f, val message: String = "", val id: Long = -1)

class AppUpdateViewModel private constructor(application: Application) : AndroidViewModel(application) {
    // Main and settings activities share one download monitor for this process.
    companion object {
        @Volatile private var instance: AppUpdateViewModel? = null
        fun get(context: Context): AppUpdateViewModel = instance ?: synchronized(this) {
            instance ?: AppUpdateViewModel(context.applicationContext as Application).also { instance = it }
        }
    }

    private val context = application.applicationContext
    private val downloads = context.getSystemService(DownloadManager::class.java)
    private val prefs = context.getSharedPreferences("app_updates", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(UpdateState())
    val state = mutable.asStateFlow()
    private var running = false
    private val apk: File get() = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "updates/app-update.apk")

    init {
        if (prefs.getLong("id", -1) >= 0) {
            if (prefs.getLong("versionCode", 0) > BuildConfig.VERSION_CODE) checkForUpdate()
            else clearDownload()
        }
    }

    fun checkForUpdate() {
        if (running) return
        running = true
        viewModelScope.launch {
            var operation = context.getString(R.string.update_op_check)
            try {
                var id = prefs.getLong("id", -1)
                if (id >= 0 && prefs.getLong("versionCode", 0) <= BuildConfig.VERSION_CODE) { clearDownload(); id = -1 }
                if (id < 0 || mutable.value.stage == UpdateStage.FAILED) {
                    clearDownload()
                    mutable.value = UpdateState(UpdateStage.CHECKING)
                    val update = AppUpdateClient.check()
                    if (update == null) { mutable.value = UpdateState(message = context.getString(R.string.update_already_latest)); return@launch }
                    operation = context.getString(R.string.update_op_download)
                    withContext(Dispatchers.IO) {
                        val directory = checkNotNull(apk.parentFile)
                        check(directory.isDirectory || directory.mkdirs()) { context.getString(R.string.update_mkdir_failed) }
                    }
                    val request = DownloadManager.Request(Uri.parse(update.downloadUrl))
                        .setTitle(context.getString(R.string.update_download_title, update.versionName))
                        .setDescription(context.getString(R.string.update_download_desc))
                        .setMimeType("application/vnd.android.package-archive")
                        .setAllowedOverMetered(false)
                        .setAllowedOverRoaming(false)
                        .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
                        .setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, "updates/app-update.apk")
                    id = downloads.enqueue(request)
                    prefs.edit().putLong("id", id).putLong("versionCode", update.versionCode)
                        .putString("versionName", update.versionName)
                        .putLong("size", update.sizeBytes).apply()
                }
                operation = context.getString(R.string.update_op_download)
                val current = UpdateState(UpdateStage.DOWNLOADING, prefs.getString("versionName", "").orEmpty(), id = id)
                while (true) {
                    val snapshot = withContext(Dispatchers.IO) {
                        downloads.query(DownloadManager.Query().setFilterById(id)).use { c ->
                            check(c.moveToFirst()) { context.getString(R.string.update_task_removed) }
                            Triple(c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)),
                                c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)),
                                c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)))
                        }
                    }
                    when (snapshot.first) {
                        DownloadManager.STATUS_SUCCESSFUL -> {
                            operation = context.getString(R.string.update_op_verify)
                            withContext(Dispatchers.IO) { verifyApk() }
                            mutable.value = current.copy(stage = UpdateStage.READY, progress = 1f, message = context.getString(R.string.update_download_ready))
                            break
                        }
                        DownloadManager.STATUS_FAILED -> error(context.getString(R.string.update_download_failed))
                        else -> mutable.value = current.copy(progress = (snapshot.second.toFloat() / prefs.getLong("size", 1)).coerceIn(0f, 1f),
                            message = context.getString(if (snapshot.first == DownloadManager.STATUS_PAUSED) R.string.update_waiting_wifi else R.string.update_downloading_bg))
                    }
                    delay(1000)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val message = when (error) {
                    is AppUpdateCheckException -> error.message!!
                    is java.net.SocketTimeoutException -> context.getString(R.string.update_op_timeout, operation)
                    is java.net.UnknownHostException -> context.getString(R.string.update_op_no_network, operation)
                    else -> context.getString(R.string.update_op_failed, operation)
                }
                mutable.value = mutable.value.copy(stage = UpdateStage.FAILED, message = message)
            } finally { running = false }
        }
    }

    @Suppress("DEPRECATION")
    private fun verifyApk() {
        check(apk.isFile && apk.length() == prefs.getLong("size", -1)) { context.getString(R.string.update_apk_incomplete) }
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val pm = context.packageManager
        val downloaded = checkNotNull(pm.getPackageArchiveInfo(apk.absolutePath, flags)) { context.getString(R.string.update_apk_unreadable) }
        val installed = pm.getPackageInfo(context.packageName, flags)
        val code = if (Build.VERSION.SDK_INT >= 28) downloaded.longVersionCode else downloaded.versionCode.toLong()
        check(downloaded.packageName == context.packageName && code == prefs.getLong("versionCode", -1) && code > BuildConfig.VERSION_CODE) { context.getString(R.string.update_apk_version_mismatch) }
        val incoming = if (Build.VERSION.SDK_INT >= 28) downloaded.signingInfo?.apkContentsSigners else downloaded.signatures
        val existing = if (Build.VERSION.SDK_INT >= 28) installed.signingInfo?.apkContentsSigners else installed.signatures
        check(!incoming.isNullOrEmpty() && !existing.isNullOrEmpty() && incoming.toSet() == existing.toSet()) { context.getString(R.string.update_apk_signature_mismatch) }
    }

    fun installIntent(): Intent {
        check(mutable.value.stage == UpdateStage.READY)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
        return Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    private fun clearDownload() {
        val id = prefs.getLong("id", -1)
        if (id >= 0) downloads.remove(id)
        apk.delete()
        prefs.edit().clear().apply()
    }
}
