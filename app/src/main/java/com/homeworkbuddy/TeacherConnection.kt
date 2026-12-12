package com.homeworkbuddy

import android.Manifest
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

object TeacherDeviceStore {
    private const val PREFS = "teacher_gateway_v1"
    private const val DEVICE_ID = "device_id"
    private const val DEVICE_NAME = "device_name"
    private const val WS_URL = "websocket_url"
    private const val TOKEN = "token"
    private const val SERVICE = "service"
    private const val REPAIR_REQUIRED = "standalone_repair_required"
    fun defaultDeviceId(context: Context): String = "homework-tablet-" + android.provider.Settings.Secure.getString(context.contentResolver, android.provider.Settings.Secure.ANDROID_ID).takeLast(8)

    fun config(context: Context): TeacherConnectionConfig? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val rawUrl = prefs.getString(WS_URL, null) ?: return null
        if (!TeacherPairing.canReuseStoredConnection(rawUrl, prefs.getString(SERVICE, null))) return null
        val url = TeacherPairing.normalizeConnectionUrl(rawUrl)
        if (url != rawUrl) {
            prefs.edit().putString(WS_URL, url).putString(SERVICE, TeacherPairing.SERVICE).apply()
        }
        val token = prefs.getString(TOKEN, null)?.let(TeacherTokenCipher::decrypt)?.takeIf { it.isNotBlank() } ?: return null
        return TeacherConnectionConfig(
            prefs.getString(DEVICE_ID, defaultDeviceId(context)) ?: defaultDeviceId(context),
            prefs.getString(DEVICE_NAME, "学习平板") ?: "学习平板",
            url,
            token,
        )
    }

    @Synchronized fun save(context: Context, config: TeacherConnectionConfig) {
        val normalizedUrl = TeacherPairing.normalizeConnectionUrl(config.websocketUrl)
        require(config.token.isNotBlank())
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val editor = prefs.edit()
        editor
            .putString(SERVICE, TeacherPairing.SERVICE)
            .remove(REPAIR_REQUIRED)
            .putString(DEVICE_ID, config.deviceId)
            .putString(DEVICE_NAME, config.deviceName)
            .putString(WS_URL, normalizedUrl)
            .putString(TOKEN, TeacherTokenCipher.encrypt(config.token))
            .apply()
    }

    @Synchronized fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(DEVICE_ID)
            .remove(DEVICE_NAME)
            .remove(WS_URL)
            .remove(SERVICE)
            .remove(REPAIR_REQUIRED)
            .remove(TOKEN)
            .apply()
    }

    /** Run before service startup; never decrypt or forward credentials from a retired gateway. */
    @Synchronized fun migrateStandalone(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val url = prefs.getString(WS_URL, null) ?: return
        if (TeacherPairing.canReuseStoredConnection(url, prefs.getString(SERVICE, null))) {
            val normalizedUrl = TeacherPairing.normalizeConnectionUrl(url)
            prefs.edit().putString(WS_URL, normalizedUrl).putString(SERVICE, TeacherPairing.SERVICE).commit()
        } else {
            prefs.edit().remove(WS_URL).remove(TOKEN).remove(SERVICE)
                .putBoolean(REPAIR_REQUIRED, true).commit()
            TeacherConnectionState.disconnected(pairingHint(context))
        }
    }

    fun pairingHint(context: Context): String =
        if (context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(REPAIR_REQUIRED, false))
            "旧的本地网关绑定已停用，请用 cyeam device pair 生成新二维码后重新配对"
        else "尚未配对独立网关，请用 cyeam device pair 生成配对二维码"

}

/** Runtime state is deliberately separate from the Trello "connected" state. */
data class TeacherConnectionSnapshot(val status: String, val lastError: String?)

object TeacherConnectionState {
    @Volatile var status: String = "未配对"
        private set
    @Volatile var lastConnectedAt: Long? = null
        private set
    @Volatile var lastError: String? = null
        private set

    private val listeners = CopyOnWriteArraySet<(TeacherConnectionSnapshot) -> Unit>()

    fun snapshot() = TeacherConnectionSnapshot(status, lastError)

    fun addChangeListener(listener: (TeacherConnectionSnapshot) -> Unit) {
        listeners += listener
    }

    fun removeChangeListener(listener: (TeacherConnectionSnapshot) -> Unit) {
        listeners -= listener
    }

    fun connecting() { status = "正在连接"; lastError = null; notifyChanged() }
    fun connected() { status = "已连接"; lastConnectedAt = System.currentTimeMillis(); lastError = null; notifyChanged() }
    fun disconnected(error: String?) { status = "未连接"; lastError = error; notifyChanged() }

    private fun notifyChanged() {
        val snapshot = snapshot()
        listeners.forEach { it(snapshot) }
    }
}

object TeacherPairingClient {
    fun pair(context: Context, rawQr: String, requestedName: String): TeacherConnectionConfig {
        val pairing = TeacherPairing.request(rawQr)
        val body = JSONObject()
            .put("code", pairing.code)
            .put("device_id", TeacherDeviceStore.defaultDeviceId(context))
            .put("device_name", requestedName)
            .put("device_kind", "android")
        val connection = (URL(pairing.url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json")
        }
        try {
            connection.outputStream.bufferedWriter().use { it.write(body.toString()) }
            val text = (if (connection.responseCode in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (connection.responseCode !in 200..299) {
                val reason = runCatching { JSONObject(text).optString("error") }.getOrDefault("")
                throw IllegalStateException(reason.ifBlank { "配对失败，请重新生成二维码后再试" })
            }
            return TeacherPairing.response(JSONObject(text))
        } finally {
            connection.disconnect()
        }
    }
}

class TeacherConnectionService : Service() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocaleManager.wrapContext(newBase))
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()
    private var worker = Executors.newSingleThreadExecutor()
    private val pollScheduler = Executors.newSingleThreadScheduledExecutor()
    @Volatile private var running = false
    private var connectionGeneration = 0L
    @Volatile private var connectionConfig: TeacherConnectionConfig? = null
    private var pollFuture: ScheduledFuture<*>? = null
    @Volatile private var toolsReported = false
    @Volatile private var activeUntilMs = 0L
    private var failureAttempts = 0
    @Volatile private var stopped = false
    private var cameraCaptureDepth = 0
    private var speechDepth = 0

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopped = true
                resetConnection()
                TeacherConnectionState.disconnected("已解除绑定")
                stopForeground(STOP_FOREGROUND_DETACH)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SPEECH_BEGIN -> { speechDepth++; refreshForeground(); return START_STICKY }
            ACTION_SPEECH_END -> { speechDepth = (speechDepth - 1).coerceAtLeast(0); refreshForeground(); return START_STICKY }
            ACTION_CAMERA_CAPTURE_BEGIN -> {
                cameraCaptureDepth++
                refreshForeground()
                return START_STICKY
            }
            ACTION_CAMERA_CAPTURE_END -> {
                cameraCaptureDepth = (cameraCaptureDepth - 1).coerceAtLeast(0)
                refreshForeground()
                return START_STICKY
            }
        }
        stopped = false
        if (intent?.action == ACTION_RECONNECT || (running && connectionConfig != TeacherDeviceStore.config(this))) {
            resetConnection()
            failureAttempts = 0
        }
        refreshForeground()
        if (!running) connect()
        return START_STICKY
    }

    private fun refreshForeground() {
        var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING
        if (speechDepth > 0) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        // Opening the camera while the device is locked requires a camera-type
        // foreground service (Android 12+); carry the type only while a remote
        // capture runs so boot-time starts stay a plain remoteMessaging service.
        if (cameraCaptureDepth > 0 && ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        }
        runCatching {
            ServiceCompat.startForeground(this, HomeworkReminderReceiver.NOTIFICATION_ID, HomeworkReminderReceiver.foregroundNotification(this), types)
        }.onFailure { Log.w("TeacherConnection", "startForeground(types=$types) failed", it) }
    }

    override fun onDestroy() {
        stopped = true
        resetConnection(recreateWorker = false)
        TeacherConnectionState.disconnected("李老师连接已停止")
        pollScheduler.shutdownNow()
        stopForeground(STOP_FOREGROUND_DETACH)
        super.onDestroy()
    }

    // Android 15 limits dataSync foreground services to a fixed runtime.  If
    // this callback is ignored Android kills the whole app a few seconds later,
    // which looks like a random flash/crash when returning from another app.
    override fun onTimeout(startId: Int) {
        stopConnectionAfterTimeout()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopConnectionAfterTimeout()
    }

    private fun stopConnectionAfterTimeout() {
        stopped = true
        resetConnection()
        TeacherConnectionState.disconnected("后台连接已停止，请重新打开应用")
        stopForeground(STOP_FOREGROUND_DETACH)
        stopSelf()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** Invalidate callbacks before stopping polling; old commands cannot move to the new binding. */
    @Synchronized private fun resetConnection(recreateWorker: Boolean = true) {
        connectionGeneration++
        running = false
        pollFuture?.cancel(false)
        pollFuture = null
        toolsReported = false
        activeUntilMs = 0L
        connectionConfig = null
        worker.shutdownNow()
        if (recreateWorker) worker = Executors.newSingleThreadExecutor()
    }

    @Synchronized private fun isCurrent(generation: Long): Boolean =
        !stopped && running && connectionGeneration == generation

    @Synchronized private fun connect() {
        if (stopped || running) return
        val config = TeacherDeviceStore.config(this) ?: run {
            TeacherConnectionState.disconnected(TeacherDeviceStore.pairingHint(this))
            stopForeground(STOP_FOREGROUND_DETACH)
            stopSelf()
            return
        }
        pollFuture?.cancel(false)
        pollFuture = null
        TeacherConnectionState.connecting()
        connectionConfig = config
        running = true
        toolsReported = false
        val generation = ++connectionGeneration
        schedulePoll(config, generation, 0L)
    }

    @Synchronized private fun schedulePoll(config: TeacherConnectionConfig, generation: Long, delayMs: Long) {
        if (!isCurrent(generation)) return
        pollFuture?.cancel(false)
        pollFuture = pollScheduler.schedule({ pollOnce(config, generation) }, delayMs, TimeUnit.MILLISECONDS)
    }

    private fun pollOnce(config: TeacherConnectionConfig, generation: Long) {
        if (!isCurrent(generation)) return
        try {
            val payload = JSONObject()
            if (!toolsReported) {
                payload.put("tools", McpTools.definitions())
            }
            val request = Request.Builder()
                .url(config.websocketUrl)
                .header("Device-Id", config.deviceId)
                .header("Authorization", "Bearer ${config.token}")
                .header("Accept", "application/json")
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()

            client.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!isCurrent(generation)) return
                if (response.code == 401) {
                    toolsReported = false
                    TeacherConnectionState.disconnected("设备凭证已失效，请重新配对")
                    schedulePoll(config, generation, DEFAULT_POLL_INTERVAL_MS)
                    return
                }
                if (!response.isSuccessful) {
                    val reason = runCatching { JSONObject(text).optString("error") }.getOrDefault("")
                        .ifBlank { "HTTP ${response.code}" }
                    handlePollFailure(config, generation, reason)
                    return
                }
                val body = JSONObject(text)
                if (!TeacherPairing.isGateway(body)) {
                    handlePollFailure(config, generation, "李老师连接协议不兼容")
                    return
                }
                failureAttempts = 0
                val toolsRequired = body.optBoolean("tools_required", false)
                toolsReported = !toolsRequired
                TeacherConnectionState.connected()

                val pollIntervalMs = body.optLong("poll_interval_ms", DEFAULT_POLL_INTERVAL_MS).coerceAtLeast(1_000L)
                val activeIntervalMs = body.optLong("active_poll_interval_ms", DEFAULT_ACTIVE_POLL_INTERVAL_MS).coerceAtLeast(1_000L)
                val operations = body.optJSONArray("operations")
                val hasOperations = operations != null && operations.length() > 0
                if (hasOperations) {
                    activeUntilMs = System.currentTimeMillis() + ACTIVE_WINDOW_MS
                    for (i in 0 until operations!!.length()) {
                        val op = operations.optJSONObject(i) ?: continue
                        dispatchOperation(config, op, generation)
                    }
                }

                val nextDelay = when {
                    toolsRequired -> 500L
                    System.currentTimeMillis() < activeUntilMs -> activeIntervalMs
                    else -> pollIntervalMs
                }
                schedulePoll(config, generation, nextDelay)
            }
        } catch (error: Throwable) {
            if (!isCurrent(generation)) return
            handlePollFailure(config, generation, error.message ?: "连接失败")
        }
    }

    @Synchronized private fun handlePollFailure(config: TeacherConnectionConfig, generation: Long, message: String) {
        if (!isCurrent(generation)) return
        val delay = (1_000L shl failureAttempts.coerceAtMost(6)).coerceAtMost(DEFAULT_POLL_INTERVAL_MS)
        failureAttempts++
        TeacherConnectionState.disconnected(message)
        schedulePoll(config, generation, delay)
    }

    private fun dispatchOperation(config: TeacherConnectionConfig, operation: JSONObject, generation: Long) {
        val operationId = operation.optString("operation_id").takeIf { it.isNotBlank() } ?: return
        val name = operation.optString("name").takeIf { it.isNotBlank() } ?: return
        val arguments = operation.optJSONObject("arguments") ?: JSONObject()
        val currentWorker = synchronized(this) { if (isCurrent(generation)) worker else null } ?: return
        currentWorker.execute {
            if (!isCurrent(generation) || Thread.currentThread().isInterrupted) return@execute
            val payload = try {
                val params = JSONObject().put("name", name).put("arguments", arguments)
                val result = McpTools.call(this, params)
                JSONObject().put("result", result)
            } catch (error: Throwable) {
                val code = (error as? McpException)?.rpcCode ?: when {
                    error is kotlinx.coroutines.TimeoutCancellationException -> -32004
                    error.message?.contains("相机", ignoreCase = true) == true -> -32004
                    else -> -32000
                }
                JSONObject().put("error", JSONObject().put("code", code).put("message", error.message ?: "执行失败"))
            }
            submitOperationResult(config, operationId, payload, generation)
        }
    }

    private fun submitOperationResult(config: TeacherConnectionConfig, operationId: String, payload: JSONObject, generation: Long) {
        if (!isCurrent(generation)) return
        runCatching {
            val url = TeacherPairing.endpointUrl(config.websocketUrl, "/tablet/v1/results/$operationId")
            val request = Request.Builder()
                .url(url)
                .header("Device-Id", config.deviceId)
                .header("Authorization", "Bearer ${config.token}")
                .header("Accept", "application/json")
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(request).execute().close()
        }.onFailure { Log.w("TeacherConnection", "submitOperationResult($operationId) failed", it) }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val DEFAULT_POLL_INTERVAL_MS = 60_000L
        private const val DEFAULT_ACTIVE_POLL_INTERVAL_MS = 3_000L
        private const val ACTIVE_WINDOW_MS = 120_000L
        private const val ACTION_RECONNECT = "com.homeworkbuddy.teacher.RECONNECT"
        private const val ACTION_STOP = "com.homeworkbuddy.teacher.STOP"
        private const val ACTION_SPEECH_BEGIN = "com.homeworkbuddy.teacher.SPEECH_BEGIN"
        private const val ACTION_SPEECH_END = "com.homeworkbuddy.teacher.SPEECH_END"
        fun beginSpeech(context: Context) { context.startService(Intent(context, TeacherConnectionService::class.java).setAction(ACTION_SPEECH_BEGIN)) }
        fun endSpeech(context: Context) { runCatching { context.startService(Intent(context, TeacherConnectionService::class.java).setAction(ACTION_SPEECH_END)) } }
        private const val ACTION_CAMERA_CAPTURE_BEGIN = "com.homeworkbuddy.teacher.CAMERA_CAPTURE_BEGIN"
        private const val ACTION_CAMERA_CAPTURE_END = "com.homeworkbuddy.teacher.CAMERA_CAPTURE_END"
        fun connect(context: Context) = ContextCompat.startForegroundService(context, Intent(context, TeacherConnectionService::class.java))
        fun reconnect(context: Context) = ContextCompat.startForegroundService(context, Intent(context, TeacherConnectionService::class.java).setAction(ACTION_RECONNECT))
        fun disconnect(context: Context) = context.startService(Intent(context, TeacherConnectionService::class.java).setAction(ACTION_STOP))

        /** Adds/removes the camera foreground-service type while a remote capture runs. */
        fun beginCameraCapture(context: Context) {
            runCatching { context.startService(Intent(context, TeacherConnectionService::class.java).setAction(ACTION_CAMERA_CAPTURE_BEGIN)) }
        }
        fun endCameraCapture(context: Context) {
            runCatching { context.startService(Intent(context, TeacherConnectionService::class.java).setAction(ACTION_CAMERA_CAPTURE_END)) }
        }
    }
}
