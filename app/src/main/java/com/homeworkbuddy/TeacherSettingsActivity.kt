package com.homeworkbuddy

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource

class TeacherSettingsActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocaleManager.wrapContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { TeacherSettingsScreen(onBack = ::finish) } }
    }

    override fun onResume() {
        super.onResume()
        val policy = KioskPolicy(this)
        if (policy.isScreenshotSettingsAllowed) policy.revokeScreenshotSettings()
    }
}

@Composable
private fun TeacherSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var activeConfig by remember { mutableStateOf(TeacherDeviceStore.config(context)) }
    var connection by remember { mutableStateOf(TeacherConnectionState.snapshot()) }
    DisposableEffect(Unit) {
        val handler = Handler(Looper.getMainLooper())
        val listener: (TeacherConnectionSnapshot) -> Unit = { snapshot -> handler.post { connection = snapshot } }
        TeacherConnectionState.addChangeListener(listener)
        onDispose {
            TeacherConnectionState.removeChangeListener(listener)
            handler.removeCallbacksAndMessages(null)
        }
    }
    var name by remember { mutableStateOf(activeConfig?.deviceName ?: context.getString(R.string.teacher_default_device_name)) }
    var qrContent by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var pairing by remember { mutableStateOf(false) }
    // ZXing is bundled in the APK and decodes the camera image locally.  It does
    // not depend on Google Play services or download a scanner module at runtime.
    val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
        if (result.contents.isNullOrBlank()) {
            message = context.getString(R.string.teacher_qr_not_recognized)
        } else {
            qrContent = result.contents
            message = context.getString(R.string.teacher_qr_recognized)
        }
    }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        message = context.getString(if (granted) R.string.teacher_notif_granted else R.string.teacher_notif_denied)
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(28.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(stringResource(R.string.teacher_gateway_title), fontSize = 30.sp)
        Text(stringResource(R.string.teacher_gateway_instructions))
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.teacher_connection_status, connection.status))
                Text(stringResource(R.string.teacher_device_id, activeConfig?.deviceId ?: TeacherDeviceStore.defaultDeviceId(context)))
                Text(stringResource(R.string.teacher_connection_url, activeConfig?.websocketUrl ?: TeacherPairing.DEFAULT_CONNECTION_URL))
                if (activeConfig == null) Text(TeacherDeviceStore.pairingHint(context), color = MaterialTheme.colorScheme.primary)
                connection.lastError?.let { Text(stringResource(R.string.teacher_error_prefix, it), color = MaterialTheme.colorScheme.error) }
            }
        }
        OutlinedTextField(name, { name = it.take(40) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.teacher_device_name_label)) }, singleLine = true, enabled = !pairing)
        OutlinedTextField(qrContent, { qrContent = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.teacher_qr_content_label)) }, minLines = 3, enabled = !pairing)
        if (android.os.Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            OutlinedButton(onClick = { notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }) { Text(stringResource(R.string.teacher_allow_notifications)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(enabled = !pairing, onClick = {
                scanner.launch(ScanOptions().apply {
                    setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                    setPrompt(context.getString(R.string.teacher_qr_scan_prompt))
                    setBeepEnabled(false)
                    // Keep the parent settings activity intact on MIUI tablets.
                    // The QR scanner is happy in the current (landscape) orientation.
                    setOrientationLocked(true)
                })
            }) { Text(stringResource(R.string.teacher_scan_qr)) }
            Button(enabled = !pairing && name.isNotBlank() && qrContent.isNotBlank(), onClick = {
                pairing = true
                scope.launch {
                    try {
                        val config = withContext(Dispatchers.IO) {
                            TeacherPairingClient.pair(context, qrContent, name.trim()).also {
                                TeacherDeviceStore.save(context, it)
                                TeacherConnectionService.reconnect(context.applicationContext)
                            }
                        }
                        activeConfig = config
                        qrContent = ""
                        message = context.getString(R.string.teacher_paired_connecting)
                    } catch (error: kotlinx.coroutines.CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        message = error.message ?: context.getString(R.string.teacher_pairing_failed)
                    } finally {
                        pairing = false
                    }
                }
            }) { Text(stringResource(if (pairing) R.string.teacher_pairing_progress else R.string.teacher_save_and_connect)) }
            OutlinedButton(enabled = !pairing && activeConfig != null, onClick = { TeacherConnectionService.disconnect(context); TeacherDeviceStore.clear(context); activeConfig = null; message = context.getString(R.string.teacher_unbound_done) }) { Text(stringResource(R.string.teacher_unbind)) }
        }
        OutlinedButton(enabled = !pairing && android.os.Build.VERSION.SDK_INT >= 30, onClick = {
            val policy = KioskPolicy(context)
            policy.allowScreenshotSettings()
            runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }.onFailure {
                if (policy.isScreenshotSettingsAllowed) policy.revokeScreenshotSettings()
                message = context.getString(R.string.teacher_screenshot_settings_error, it.message.orEmpty())
            }
        }) { Text(stringResource(R.string.teacher_configure_screenshot)) }
        message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
        Spacer(Modifier.height(4.dp))
        OutlinedButton(enabled = !pairing, onClick = onBack) { Text(stringResource(R.string.back_to_parent_settings)) }
    }
}
