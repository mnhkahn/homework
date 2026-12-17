package com.homeworkbuddy

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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

/** Parent-visible link state derived from the stored binding and the live gateway connection. */
internal enum class GatewayLink { UNPAIRED, CONNECTING, CONNECTED, OFFLINE }

internal fun gatewayLink(paired: Boolean, connection: TeacherConnectionSnapshot): GatewayLink = when {
    !paired -> GatewayLink.UNPAIRED
    connection.status == "已连接" -> GatewayLink.CONNECTED
    connection.status == "正在连接" -> GatewayLink.CONNECTING
    else -> GatewayLink.OFFLINE
}

@Composable
internal fun rememberGatewayConnection(): TeacherConnectionSnapshot {
    var connection by remember { mutableStateOf(TeacherConnectionState.snapshot()) }
    DisposableEffect(Unit) {
        val handler = Handler(Looper.getMainLooper())
        val listener: (TeacherConnectionSnapshot) -> Unit = { handler.post { connection = it } }
        TeacherConnectionState.addChangeListener(listener)
        onDispose {
            TeacherConnectionState.removeChangeListener(listener)
            handler.removeCallbacksAndMessages(null)
        }
    }
    return connection
}

private val ConnectedGreen = Color(0xFF2E7D32)
private val ConnectingAmber = Color(0xFF765B11)

@Composable
internal fun gatewayLinkColor(link: GatewayLink): Color = when (link) {
    GatewayLink.CONNECTED -> ConnectedGreen
    GatewayLink.CONNECTING -> ConnectingAmber
    GatewayLink.OFFLINE -> MaterialTheme.colorScheme.error
    GatewayLink.UNPAIRED -> MaterialTheme.colorScheme.onSurfaceVariant
}

/** Colored dot + label; shared by the parent-settings card and the gateway page. */
@Composable
internal fun StatusDotRow(label: String, color: Color, detail: String? = null) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(12.dp).clip(CircleShape).background(color))
        Spacer(Modifier.size(10.dp))
        Text(label, color = color, fontWeight = FontWeight.Medium)
        detail?.let { Text(" · $it", color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@Composable
internal fun GatewayStatusRow(link: GatewayLink, deviceName: String? = null) {
    val label = stringResource(when (link) {
        GatewayLink.UNPAIRED -> R.string.teacher_state_unpaired
        GatewayLink.CONNECTING -> R.string.teacher_state_connecting
        GatewayLink.CONNECTED -> R.string.teacher_state_connected
        GatewayLink.OFFLINE -> R.string.teacher_state_offline
    })
    StatusDotRow(label, gatewayLinkColor(link), deviceName)
}

private fun hasNotificationPermission(context: Context): Boolean =
    Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

@Composable
private fun TeacherSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var activeConfig by remember { mutableStateOf(TeacherDeviceStore.config(context)) }
    val connection = rememberGatewayConnection()
    val paired = activeConfig != null
    val link = gatewayLink(paired, connection)
    var showPairing by remember { mutableStateOf(!paired) }
    var screenshotOn by remember { mutableStateOf(ScreenCaptureService.available) }
    var notificationOn by remember { mutableStateOf(hasNotificationPermission(context)) }
    LifecycleResumeEffect(Unit) {
        screenshotOn = ScreenCaptureService.available
        notificationOn = hasNotificationPermission(context)
        onPauseOrDispose { }
    }

    var name by remember { mutableStateOf(activeConfig?.deviceName ?: context.getString(R.string.teacher_default_device_name)) }
    var pairingInfo by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var pairing by remember { mutableStateOf(false) }
    var confirmUnbind by remember { mutableStateOf(false) }
    // ZXing is bundled in the APK and decodes the camera image locally.  It does
    // not depend on Google Play services or download a scanner module at runtime.
    val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
        if (result.contents.isNullOrBlank()) {
            error = context.getString(R.string.teacher_qr_not_recognized)
        } else {
            pairingInfo = result.contents
            error = null
            notice = context.getString(R.string.teacher_qr_recognized)
        }
    }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        notificationOn = granted
        if (!granted) error = context.getString(R.string.teacher_notif_denied)
    }

    if (confirmUnbind) AlertDialog(
        onDismissRequest = { confirmUnbind = false },
        text = { Text(stringResource(R.string.teacher_unbind_confirm)) },
        confirmButton = {
            TextButton(onClick = {
                confirmUnbind = false
                TeacherConnectionService.disconnect(context)
                TeacherDeviceStore.clear(context)
                activeConfig = null
                pairingInfo = ""
                notice = null
                error = null
                showPairing = true
            }) { Text(stringResource(R.string.teacher_unbind), color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = { confirmUnbind = false }) { Text(stringResource(R.string.cancel)) } },
    )

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 28.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilledTonalIconButton(
                onClick = onBack,
                modifier = Modifier.size(58.dp),
                colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
            ) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.back_to_parent_settings), modifier = Modifier.size(32.dp)) }
            Spacer(Modifier.size(16.dp))
            Text(stringResource(R.string.teacher_gateway_title), fontSize = 30.sp, fontWeight = FontWeight.Medium)
        }

        Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = gatewayLinkColor(link).copy(alpha = 0.12f))) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                GatewayStatusRow(link)
                val config = activeConfig
                if (config != null) {
                    Text(config.deviceName, fontSize = 21.sp, fontWeight = FontWeight.Medium)
                    Text(stringResource(R.string.teacher_device_id, config.deviceId), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                } else {
                    Text(stringResource(R.string.teacher_gateway_unpaired_desc), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (link == GatewayLink.OFFLINE) connection.lastError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }

        if (paired && !showPairing) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text(stringResource(R.string.teacher_features_title), fontSize = 21.sp, fontWeight = FontWeight.Medium)
                    PermissionRow(
                        Icons.Outlined.Notifications, R.string.teacher_feature_notification, R.string.teacher_feature_notification_desc,
                        granted = notificationOn, unsupported = false,
                        actionLabel = R.string.teacher_allow_notifications, onAction = { notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS) },
                    )
                    PermissionRow(
                        Icons.Outlined.PhotoCamera, R.string.teacher_feature_screenshot, R.string.teacher_feature_screenshot_desc,
                        granted = screenshotOn, unsupported = Build.VERSION.SDK_INT < 30,
                        actionLabel = R.string.teacher_configure_screenshot, onAction = {
                            val policy = KioskPolicy(context)
                            policy.allowScreenshotSettings()
                            runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }.onFailure {
                                if (policy.isScreenshotSettingsAllowed) policy.revokeScreenshotSettings()
                                error = context.getString(R.string.teacher_screenshot_settings_error, it.message.orEmpty())
                            }
                        },
                    )
                }
            }
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.teacher_repair_desc), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(enabled = !pairing, onClick = { pairingInfo = ""; notice = null; error = null; showPairing = true }) { Text(stringResource(R.string.teacher_repair)) }
                        OutlinedButton(enabled = !pairing, onClick = { confirmUnbind = true }) { Text(stringResource(R.string.teacher_unbind), color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
        } else {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    PairingStep("1", R.string.teacher_pair_step_1)
                    PairingStep("2", R.string.teacher_pair_step_2)
                    PairingStep("3", R.string.teacher_pair_step_3)
                    OutlinedTextField(name, { name = it.take(40) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.teacher_device_name_label)) }, singleLine = true, enabled = !pairing)
                    OutlinedTextField(pairingInfo, { pairingInfo = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.teacher_pairing_info_label)) }, minLines = 3, maxLines = 6, enabled = !pairing)
                    Button(modifier = Modifier.fillMaxWidth(), enabled = !pairing && name.isNotBlank() && pairingInfo.isNotBlank(), onClick = {
                        pairing = true
                        notice = null
                        error = null
                        scope.launch {
                            try {
                                val config = withContext(Dispatchers.IO) {
                                    TeacherPairingClient.pair(context, pairingInfo, name.trim()).also {
                                        TeacherDeviceStore.save(context, it)
                                        TeacherConnectionService.reconnect(context.applicationContext)
                                    }
                                }
                                activeConfig = config
                                pairingInfo = ""
                                showPairing = false
                            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                throw cancelled
                            } catch (failure: Exception) {
                                error = failure.message ?: context.getString(R.string.teacher_pairing_failed)
                            } finally {
                                pairing = false
                            }
                        }
                    }) { Text(stringResource(if (pairing) R.string.teacher_pairing_progress else R.string.teacher_save_and_connect)) }
                    OutlinedButton(modifier = Modifier.fillMaxWidth(), enabled = !pairing, onClick = {
                        scanner.launch(ScanOptions().apply {
                            setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                            setPrompt(context.getString(R.string.teacher_qr_scan_prompt))
                            setBeepEnabled(false)
                            // Keep the parent settings activity intact on MIUI tablets.
                            // The QR scanner is happy in the current (landscape) orientation.
                            setOrientationLocked(true)
                        })
                    }) { Icon(Icons.Outlined.QrCodeScanner, null); Spacer(Modifier.size(7.dp)); Text(stringResource(R.string.teacher_scan_qr)) }
                    Text(stringResource(R.string.teacher_scan_hint), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                    if (paired) TextButton(onClick = { showPairing = false }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.cancel)) }
                }
            }
        }

        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        notice?.let { Text(it, color = ConnectedGreen) }
    }
}

@Composable
private fun PairingStep(number: String, text: Int) {
    Row {
        Box(Modifier.size(26.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary), contentAlignment = Alignment.Center) {
            Text(number, color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.Medium, fontSize = 14.sp)
        }
        Spacer(Modifier.size(12.dp))
        Text(stringResource(text), modifier = Modifier.padding(top = 2.dp))
    }
}

@Composable
private fun PermissionRow(icon: ImageVector, title: Int, description: Int, granted: Boolean, unsupported: Boolean, actionLabel: Int, onAction: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.size(12.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(title), fontWeight = FontWeight.Medium)
            Text(stringResource(description), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
        }
        Spacer(Modifier.size(12.dp))
        when {
            unsupported -> Text(stringResource(R.string.teacher_permission_unsupported), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
            granted -> Icon(Icons.Outlined.CheckCircle, stringResource(R.string.teacher_permission_granted), tint = ConnectedGreen)
            else -> OutlinedButton(onClick = onAction) { Text(stringResource(actionLabel)) }
        }
    }
}
