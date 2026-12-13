package com.homeworkbuddy

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ManageSearch
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.AdminPanelSettings
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Calculate
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Save
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.fragment.app.FragmentActivity
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

private class ParentPinStore(context: Context) {
    private val prefs = context.getSharedPreferences("parent_pin", Context.MODE_PRIVATE)
    val hasPin: Boolean get() = prefs.contains("hash")

    fun set(pin: String) {
        val salt = ByteArray(24).also(SecureRandom()::nextBytes)
        prefs.edit()
            .putString("salt", Base64.getEncoder().encodeToString(salt))
            .putString("hash", hash(pin, salt))
            .apply()
    }

    fun verify(pin: String): Boolean {
        val salt = runCatching { Base64.getDecoder().decode(prefs.getString("salt", "")) }.getOrNull() ?: return false
        val expected = prefs.getString("hash", null) ?: return false
        return MessageDigest.isEqual(expected.toByteArray(), hash(pin, salt).toByteArray())
    }

    fun clearSession() { prefs.edit().remove("authenticated_until").apply() }

    fun isSessionValid(now: Long = System.currentTimeMillis()): Boolean =
        prefs.getLong("authenticated_until", 0L) > now

    fun markAuthenticated(now: Long = System.currentTimeMillis()) {
        // A short session survives an Activity recreation while the local QR
        // scanner owns the camera, but never turns the parent PIN into a
        // permanent bypass.
        prefs.edit().putLong("authenticated_until", now + 5 * 60_000L).apply()
    }

    private fun hash(pin: String, salt: ByteArray): String {
        var value = salt + pin.toByteArray()
        repeat(100_000) { value = MessageDigest.getInstance("SHA-256").digest(value) }
        return Base64.getEncoder().encodeToString(value)
    }
}

class KioskSettingsActivity : FragmentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocaleManager.wrapContext(newBase))
    }

    var parentAuthRevision by mutableIntStateOf(0)
        private set
    internal var recreatingForLocale = false

    override fun onStop() {
        if (!isChangingConfigurations && !recreatingForLocale && ParentTotpStore(this).configured) { ParentPinStore(this).clearSession(); parentAuthRevision++ }
        super.onStop()
    }

    override fun onDestroy() {
        if (isFinishing && ParentTotpStore(this).configured) ParentPinStore(this).clearSession()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        val policy = KioskPolicy(this)
        if (policy.isScreenshotSettingsAllowed) policy.revokeScreenshotSettings()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        setContent {
            MaterialTheme {
                val contentModifier = if (BuildConfig.PLAY_DISTRIBUTION) Modifier.systemBarsPadding() else Modifier
                Box(Modifier.fillMaxSize().then(contentModifier)) {
                    ParentGate(this@KioskSettingsActivity)
                }
            }
        }
    }
}

@Composable
private fun ParentGate(activity: KioskSettingsActivity) {
    val store = remember { ParentPinStore(activity) }
    val totp = remember { ParentTotpStore(activity) }
    var authenticated by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(!totp.configured && store.isSessionValid()) }
    val authRevision = activity.parentAuthRevision
    LaunchedEffect(authRevision) { if (authRevision > 0 && !store.isSessionValid()) authenticated = false }
    var useRecovery by remember { mutableStateOf(false) }
    var hasPin by remember { mutableStateOf(store.hasPin) }
    var pin by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    // Some vendors expose face unlock only through the device credential path,
    // rather than as BIOMETRIC_WEAK.  Supporting both lets the system present
    // the familiar face/fingerprint/PIN sheet instead of forcing our local PIN.
    val systemAuthAvailable = remember {
        BiometricManager.from(activity).canAuthenticate(
            BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL,
        ) == BiometricManager.BIOMETRIC_SUCCESS
    }
    val promptInfo = remember {
        BiometricPrompt.PromptInfo.Builder()
            .setTitle(activity.getString(R.string.parent_auth_title))
            .setSubtitle(activity.getString(R.string.parent_auth_biometric_subtitle))
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
            .build()
    }
    val biometricPrompt = remember(activity) {
        BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                store.markAuthenticated(); authenticated = true
                error = null
            }

            override fun onAuthenticationFailed() {
                error = activity.getString(R.string.parent_auth_biometric_failed)
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                if (errorCode != BiometricPrompt.ERROR_USER_CANCELED) {
                    error = errString.toString()
                }
            }
        })
    }

    if (authenticated) {
        KioskSettingsScreen(activity)
        return
    }
    Surface(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().padding(28.dp), contentAlignment = Alignment.Center) {
            FilledTonalIconButton(
                onClick = activity::finish,
                modifier = Modifier.align(Alignment.TopStart).size(58.dp),
                colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
            ) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.back), modifier = Modifier.size(32.dp)) }
            val gateWidth = if (BuildConfig.PLAY_DISTRIBUTION) .78f else .55f
            Column(Modifier.fillMaxWidth(gateWidth), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(if (totp.configured || hasPin) R.string.parent_auth_title else R.string.parent_set_pin_title), fontSize = 28.sp, fontWeight = FontWeight.Medium)
                if (hasPin && !totp.configured && systemAuthAvailable) {
                    Spacer(Modifier.height(14.dp))
                    OutlinedButton(onClick = { biometricPrompt.authenticate(promptInfo) }) {
                        Icon(Icons.Outlined.Face, null)
                        Spacer(Modifier.size(8.dp))
                        Text(stringResource(R.string.parent_auth_use_biometric))
                    }
                    Text(stringResource(R.string.parent_auth_alt_hint), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
                }
                Spacer(Modifier.height(18.dp))
                OutlinedTextField(pin, { pin = if (totp.configured && useRecovery) it.filter(Char::isLetterOrDigit).uppercase().take(16) else it.filter(Char::isDigit).take(if (totp.configured) 6 else 8) }, label = { Text(stringResource(if (totp.configured) { if (useRecovery) R.string.parent_auth_recovery_code else R.string.parent_auth_totp_code } else R.string.parent_auth_pin_label)) }, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = if (totp.configured && useRecovery) KeyboardType.Password else KeyboardType.NumberPassword), singleLine = true)
                if (totp.configured) TextButton(onClick = { useRecovery = !useRecovery; pin = ""; error = null }) { Text(stringResource(if (useRecovery) R.string.parent_auth_switch_totp else R.string.parent_auth_switch_recovery)) }
                if (!hasPin && !totp.configured) {
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(confirm, { confirm = it.filter(Char::isDigit).take(8) }, label = { Text(stringResource(R.string.parent_auth_confirm_pin)) }, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), singleLine = true)
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 10.dp)) }
                Spacer(Modifier.height(18.dp))
                Button(onClick = {
                    when {
                        totp.configured && totp.verify(pin, useRecovery) -> { store.markAuthenticated(); authenticated = true; error = null }
                        totp.configured -> error = activity.getString(if (System.currentTimeMillis() < totp.lockedUntil) R.string.totp_too_many_attempts else R.string.totp_invalid_or_used)
                        hasPin && store.verify(pin) -> { store.markAuthenticated(); authenticated = true }
                        hasPin -> error = activity.getString(R.string.parent_auth_pin_incorrect)
                        pin.length !in 4..8 -> error = activity.getString(R.string.parent_auth_pin_length_error)
                        pin != confirm -> error = activity.getString(R.string.parent_auth_pin_mismatch)
                        else -> { store.set(pin); store.markAuthenticated(); hasPin = true; authenticated = true }
                    }
                }) { Text(stringResource(if (hasPin || totp.configured) R.string.parent_auth_enter else R.string.parent_auth_save_enter)) }
                Spacer(Modifier.height(18.dp))
                if (BuildConfig.PLAY_DISTRIBUTION) {
                    TextButton(onClick = { openPlayPrivacyPolicy(activity) }) { Text(stringResource(R.string.privacy_policy)) }
                } else AppUpdateActions(activity)
            }
        }
    }
}

@Composable
private fun KioskSettingsScreen(activity: KioskSettingsActivity) {
    var showGuide by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    if (showGuide) ParentWelcomeGuide(finishLabel = stringResource(R.string.back_to_parent_settings)) { showGuide = false }
    if (BuildConfig.PLAY_DISTRIBUTION) {
        LazyColumn(
            Modifier.fillMaxSize().padding(horizontal = 24.dp),
            contentPadding = PaddingValues(vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                TextButton(onClick = activity::finish) { Text(stringResource(R.string.back_to_homework)) }
                Text(stringResource(R.string.parent_settings_title), fontSize = 28.sp, fontWeight = FontWeight.Medium)
            }
            item { TextButton(onClick = { showGuide = true }) { Text(stringResource(R.string.parent_guide_button)) } }
            item { LanguageSettingsCard(activity) { activity.recreatingForLocale = true } }
            item { ParentTotpSettings(onChanged = { ParentPinStore(activity).clearSession() }) }
            item { PreviewRequirementsSettings(activity) }
            item { TextButton(onClick = { openPlayPrivacyPolicy(activity) }) { Text(stringResource(R.string.privacy_policy)) } }
        }
        return
    }
    val policy = remember { KioskPolicy(activity) }
    var showAppSelection by remember { mutableStateOf(false) }
    var showOpenVerification by remember { mutableStateOf(false) }
    var showRemoveOwner by remember { mutableStateOf(false) }
    var startHour by remember { mutableStateOf((policy.startMinutes / 60).toString()) }
    var startMinute by remember { mutableStateOf((policy.startMinutes % 60).toString()) }
    var endHour by remember { mutableStateOf((policy.endMinutes / 60).toString()) }
    var endMinute by remember { mutableStateOf((policy.endMinutes % 60).toString()) }
    var message by remember { mutableStateOf<String?>(null) }
    var openHistoryRevision by remember { mutableIntStateOf(0) }
    val openHistory = remember(openHistoryRevision) { TemporaryOpenHistory(activity).records() }
    val alarm = activity.getSystemService(AlarmManager::class.java)
    var screenshotAvailable by remember { mutableStateOf(ScreenCaptureService.available) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        screenshotAvailable = ScreenCaptureService.available
        openHistoryRevision++
        onPauseOrDispose { }
    }

    if (showOpenVerification) ParentCodeDialog(onDismiss = { showOpenVerification = false }, onVerified = {
        showOpenVerification = false
        policy.pause(15, activity, parentVerified = true)
        openHistoryRevision++
        message = activity.getString(R.string.kiosk_temp_open_entered, policy.temporaryOpenCountToday)
    })

    if (showRemoveOwner) AlertDialog(
        onDismissRequest = { showRemoveOwner = false },
        title = { Text(stringResource(R.string.kiosk_remove_owner_title)) },
        text = { Text(stringResource(R.string.kiosk_remove_owner_confirm)) },
        confirmButton = {
            TextButton(onClick = {
                showRemoveOwner = false
                val removed = policy.removeDeviceOwner(activity)
                openHistoryRevision++
                message = activity.getString(if (removed) R.string.kiosk_remove_owner_done else R.string.kiosk_remove_owner_failed)
            }) { Text(stringResource(R.string.kiosk_remove_owner_button), color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = { showRemoveOwner = false }) { Text(stringResource(R.string.cancel)) } },
    )

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 28.dp), contentPadding = PaddingValues(vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                FilledTonalIconButton(
                    onClick = activity::finish,
                    modifier = Modifier.size(58.dp),
                    colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
                ) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.back_to_homework), modifier = Modifier.size(32.dp)) }
                Spacer(Modifier.size(16.dp))
                Column {
                    Text(stringResource(R.string.parent_settings_title), fontSize = 30.sp, fontWeight = FontWeight.Medium)
                    Text(stringResource(if (policy.isDeviceOwner) R.string.kiosk_device_owner_enabled else R.string.kiosk_device_owner_disabled), color = if (policy.isDeviceOwner) Color(0xFF2E7D32) else MaterialTheme.colorScheme.error)
                    val modeLabel = stringResource(if (policy.mode() == KioskMode.STUDY) R.string.kiosk_mode_study else R.string.kiosk_mode_normal)
                    Text(stringResource(R.string.kiosk_current_mode, modeLabel), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        item { TextButton(onClick = { showGuide = true }) { Text(stringResource(R.string.parent_guide_button)) } }
        item { LanguageSettingsCard(activity) }
        item { ParentTotpSettings(onChanged = { ParentPinStore(activity).clearSession() }) }
        item { PreviewRequirementsSettings(activity) }
        item { HeadPoseHistoryCard() }
        item { HeadPoseSettingsCard() }
        if (!policy.isDeviceOwner) item {
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF3CE))) {
                Column(Modifier.padding(18.dp)) {
                    Text(stringResource(R.string.kiosk_adb_hint_title), fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(8.dp))
                    Text("adb shell dpm set-device-owner --user 0 com.homeworkbuddy/.HomeworkDeviceAdminReceiver", fontSize = 13.sp)
                    Text(stringResource(R.string.kiosk_adb_hint_footer), modifier = Modifier.padding(top = 8.dp))
                }
            }
        }
        if (policy.isDeviceOwner) item {
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF3CE))) {
                Column(Modifier.padding(18.dp)) {
                    Text(stringResource(R.string.kiosk_remove_owner_title), fontWeight = FontWeight.Medium)
                    Text(stringResource(R.string.kiosk_remove_owner_desc), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
                    OutlinedButton(onClick = { showRemoveOwner = true }, modifier = Modifier.padding(top = 10.dp)) {
                        Icon(Icons.Outlined.AdminPanelSettings, null); Spacer(Modifier.size(7.dp)); Text(stringResource(R.string.kiosk_remove_owner_button))
                    }
                }
            }
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFFEAF4FF)), shape = RoundedCornerShape(20.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Text(stringResource(R.string.kiosk_control_title), fontSize = 21.sp, fontWeight = FontWeight.Medium)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 10.dp)) {
                        Button(enabled = policy.isDeviceOwner, onClick = {
                            if (ParentTotpStore(activity).configured) showOpenVerification = true
                            else { policy.pause(15, activity); openHistoryRevision++; message = activity.getString(R.string.kiosk_temp_open_entered, policy.temporaryOpenCountToday) }
                        }) { Icon(Icons.Outlined.LockOpen, null); Spacer(Modifier.size(7.dp)); Text(stringResource(R.string.kiosk_temp_open_15m)) }
                        Button(enabled = policy.isDeviceOwner, onClick = { policy.guardFor(0, activity); openHistoryRevision++; message = activity.getString(R.string.kiosk_guard_today_entered) }) { Icon(Icons.Outlined.Lock, null); Spacer(Modifier.size(7.dp)); Text(stringResource(R.string.kiosk_guard_today)) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 10.dp)) {
                        OutlinedButton(enabled = policy.isDeviceOwner, onClick = { policy.resume(activity); openHistoryRevision++ }) { Icon(Icons.Outlined.RestartAlt, null); Spacer(Modifier.size(7.dp)); Text(stringResource(R.string.kiosk_end_temp_open)) }
                        OutlinedButton(enabled = policy.isDeviceOwner, onClick = policy::openStudyLauncher) { Icon(Icons.Outlined.Apps, null); Spacer(Modifier.size(7.dp)); Text(stringResource(R.string.kiosk_view_study_apps)) }
                    }
                    Text(stringResource(R.string.kiosk_temp_open_count_today, policy.temporaryOpenCountToday), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
                    Text(stringResource(R.string.kiosk_recent_open_history), fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 12.dp))
                    val dateTimeFormat = java.time.format.DateTimeFormatter.ofPattern(stringResource(R.string.date_format_month_day_time), AppLocaleManager.getEffectiveLocale(activity))
                    if (openHistory.isEmpty()) {
                        Text(stringResource(R.string.kiosk_no_open_history), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (policy.temporaryOpenUntil > 0) {
                            val lastEnd = java.time.Instant.ofEpochMilli(policy.temporaryOpenUntil).atZone(java.time.ZoneId.systemDefault())
                                .format(dateTimeFormat)
                            Text(stringResource(R.string.kiosk_legacy_planned_end, lastEnd), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    } else {
                        openHistory.take(10).forEach { record ->
                            val start = java.time.Instant.ofEpochMilli(record.startedAt).atZone(java.time.ZoneId.systemDefault()).format(dateTimeFormat)
                            val end = java.time.Instant.ofEpochMilli(record.endedAt ?: record.plannedEnd).atZone(java.time.ZoneId.systemDefault()).format(dateTimeFormat)
                            val suffix = stringResource(when {
                                record.endedAt != null -> R.string.kiosk_history_ended_early
                                System.currentTimeMillis() < record.plannedEnd -> R.string.kiosk_history_in_progress
                                else -> R.string.kiosk_history_planned_end
                            })
                            Text("$start — $end · ${record.source} · $suffix", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 5.dp))
                        }
                    }
                    message?.let { Text(it, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 10.dp)) }
                }
            }
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFFEAF4FF)), shape = RoundedCornerShape(20.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Text(stringResource(R.string.teacher_gateway_title), fontSize = 21.sp, fontWeight = FontWeight.Medium)
                    Text(stringResource(R.string.kiosk_gateway_desc), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(stringResource(if (screenshotAvailable) R.string.kiosk_screenshot_connected else R.string.kiosk_screenshot_disconnected), modifier = Modifier.padding(top = 10.dp))
                    Text(stringResource(R.string.kiosk_screenshot_desc), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedButton(enabled = Build.VERSION.SDK_INT >= 30, onClick = {
                        policy.allowScreenshotSettings()
                        runCatching { activity.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                            .onFailure {
                                if (policy.isScreenshotSettingsAllowed) policy.revokeScreenshotSettings()
                                message = activity.getString(R.string.kiosk_accessibility_open_error, it.message.orEmpty())
                            }
                    }) { Text(stringResource(R.string.teacher_configure_screenshot)) }
                    Button(onClick = { activity.startActivity(Intent(activity, TeacherSettingsActivity::class.java)) }, modifier = Modifier.padding(top = 10.dp)) { Text(stringResource(R.string.kiosk_configure_gateway)) }
                }
            }
        }
        item {
            Text(stringResource(R.string.kiosk_study_schedule_title), fontSize = 21.sp, fontWeight = FontWeight.Medium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                SmallTimeField(startHour, { startHour = it.filter(Char::isDigit).take(2) }, stringResource(R.string.time_hour))
                Text(":")
                SmallTimeField(startMinute, { startMinute = it.filter(Char::isDigit).take(2) }, stringResource(R.string.time_minute))
                Text(stringResource(R.string.time_to))
                SmallTimeField(endHour, { endHour = it.filter(Char::isDigit).take(2) }, stringResource(R.string.time_hour))
                Text(":")
                SmallTimeField(endMinute, { endMinute = it.filter(Char::isDigit).take(2) }, stringResource(R.string.time_minute))
                Button(onClick = {
                    val start = (startHour.toIntOrNull() ?: -1) * 60 + (startMinute.toIntOrNull() ?: -1)
                    val end = (endHour.toIntOrNull() ?: -1) * 60 + (endMinute.toIntOrNull() ?: -1)
                    runCatching { policy.saveSchedule(start, end, activity); message = activity.getString(R.string.kiosk_schedule_saved) }.onFailure { message = activity.getString(R.string.kiosk_schedule_invalid) }
                }) { Icon(Icons.Outlined.Save, null); Spacer(Modifier.size(7.dp)); Text(stringResource(R.string.save)) }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !alarm.canScheduleExactAlarms()) {
                OutlinedButton(onClick = { activity.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)) }, modifier = Modifier.padding(top = 8.dp)) { Icon(Icons.Outlined.Alarm, null); Spacer(Modifier.size(7.dp)); Text(stringResource(R.string.kiosk_allow_exact_alarm)) }
            }
        }
        item {
            Card(shape = RoundedCornerShape(20.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.kiosk_allowed_apps_title), fontSize = 21.sp, fontWeight = FontWeight.Medium)
                    Text(stringResource(R.string.kiosk_allowed_apps_desc), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedButton(onClick = { showAppSelection = true }) {
                        Icon(Icons.Outlined.Apps, null)
                        Spacer(Modifier.size(7.dp))
                        Text(stringResource(R.string.kiosk_select_apps))
                    }
                }
            }
        }
        if (!policy.hasUsageAccess()) item {
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF3CE))) {
                Column(Modifier.padding(18.dp)) {
                    Text(stringResource(R.string.kiosk_usage_access_hint), fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = { activity.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }) { Text(stringResource(R.string.kiosk_open_usage_access)) }
                    Text(stringResource(R.string.kiosk_usage_access_adb), fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
                }
            }
        }
    }
    if (showAppSelection) StudyAppSelectionDialog(policy) { showAppSelection = false }
}

@Composable
private fun PreviewRequirementsSettings(activity: KioskSettingsActivity) {
    val store = remember(activity) { PreviewRequirementsStore(activity) }
    var saved by remember { mutableStateOf(store.read().orEmpty()) }
    var draft by remember { mutableStateOf(saved) }
    Card {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.preview_req_title), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.preview_req_desc))
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.preview_req_title)) },
                minLines = 2,
                maxLines = 5,
            )
            Button(enabled = draft.trim() != saved, onClick = {
                store.save(draft)
                saved = store.read().orEmpty()
                draft = saved
            }) { Text(stringResource(R.string.save_to_device)) }
        }
    }
}

@Composable
private fun StudyAppSelectionDialog(policy: KioskPolicy, onDismiss: () -> Unit) {
    val apps = remember(policy) { policy.launchableApps() }
    val nonLearningBrowsers = remember(policy) { policy.nonLearningBrowserPackages() }
    var approved by remember(policy) { mutableStateOf(policy.studyPackages) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.kiosk_select_apps_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.kiosk_select_apps_dialog_desc), style = MaterialTheme.typography.bodySmall)
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                    items(apps, key = { it.packageName }) { app ->
                        val isOtherBrowser = app.packageName in nonLearningBrowsers
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = !isOtherBrowser && app.packageName in approved, enabled = app.packageName != KioskPolicy.LEARNING_BROWSER_PACKAGE && !isOtherBrowser, onCheckedChange = { checked ->
                                policy.setStudyAllowed(app.packageName, checked)
                                approved = policy.studyPackages
                            })
                            Column {
                                Text(app.label, fontWeight = FontWeight.Medium)
                                Text(app.packageName, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                if (isOtherBrowser) Text(stringResource(R.string.kiosk_browser_chrome_only), fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.done)) } },
    )
}

@Composable
private fun SmallTimeField(value: String, onValueChange: (String) -> Unit, label: String) {
    OutlinedTextField(value, onValueChange, label = { Text(label) }, singleLine = true, modifier = Modifier.size(width = 74.dp, height = 62.dp))
}

class ChildLauncherActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocaleManager.wrapContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        setContent { MaterialTheme { ChildLauncher(this) } }
        KioskPolicy(this).scheduleNextTransitions()
    }

    override fun onResume() {
        super.onResume()
        val policy = KioskPolicy(this)
        policy.markManagedActivityForeground()
        if (policy.mode() == KioskMode.STUDY) policy.applyForCurrentTime(this)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val policy = KioskPolicy(this)
        if (policy.isDeviceOwner && policy.mode() == KioskMode.STUDY) {
            // Some tablet window managers expose a Home-like close command
            // even during Lock Task. Reclaim the managed task immediately.
            Handler(Looper.getMainLooper()).postDelayed({
                if (policy.shouldRestoreStudyTask()) {
                    policy.applyForCurrentTime(this, navigate = true)
                }
            }, 200)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChildLauncher(activity: ChildLauncherActivity) {
    val policy = remember { KioskPolicy(activity) }
    val available = remember { policy.launchableApps().associateBy { it.packageName } }
    val apps = policy.studyPackages.mapNotNull(available::get).sortedBy { it.label }
    var tools by remember { mutableStateOf(StudyToolsCatalog.cachedOrDefault(activity)) }
    LaunchedEffect(Unit) {
        StudyToolsCatalog.refresh(activity)?.let { tools = it }
    }
    var volume by remember { mutableStateOf(policy.currentStudyVolume) }
    val minimumVolume = policy.minimumStudyVolume
    val maximumVolume = policy.maximumStudyVolume
    Surface(Modifier.fillMaxSize(), color = Color(0xFFFFFBFF)) {
        Column(Modifier.fillMaxSize().padding(28.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                FilledTonalIconButton(
                    onClick = {
                        activity.startActivity(Intent(activity, MainActivity::class.java))
                    },
                    modifier = Modifier.size(58.dp),
                    colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
                ) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.back_to_homework), modifier = Modifier.size(32.dp)) }
                Spacer(Modifier.size(16.dp))
                Text(stringResource(R.string.tool_study_apps), fontSize = 32.sp, fontWeight = FontWeight.Medium, modifier = Modifier.combinedClickable(onClick = {}, onLongClick = {
                    activity.startActivity(Intent(activity, KioskSettingsActivity::class.java))
                }))
            }
            Text(stringResource(R.string.launcher_subtitle), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(
                modifier = Modifier.padding(top = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(stringResource(R.string.launcher_media_volume, policy.studyVolumePercent(volume)), fontWeight = FontWeight.Medium)
                OutlinedButton(
                    enabled = volume > minimumVolume,
                    onClick = { volume = policy.setStudyVolume(volume - 1) },
                ) { Text(stringResource(R.string.volume_down)) }
                Button(
                    enabled = volume < maximumVolume,
                    onClick = { volume = policy.setStudyVolume(volume + 1) },
                ) { Text(stringResource(R.string.volume_up)) }
                Text(stringResource(R.string.launcher_min_volume, policy.studyVolumePercent(minimumVolume)), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(22.dp))
            LazyVerticalGrid(columns = GridCells.Adaptive(180.dp), modifier = Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                item(key = "homework") {
                    LauncherCard(stringResource(R.string.app_name), icon = { Icon(Icons.AutoMirrored.Outlined.MenuBook, null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary) }) {
                        activity.startActivity(Intent(activity, MainActivity::class.java))
                    }
                }
                items(tools, key = { it.id }) { tool ->
                    val label = tool.displayTitle()
                    LauncherCard(label, icon = { StudyToolIcon(tool.icon) }) {
                        activity.startActivity(GameActivity.intent(activity, tool.url, title = label, printable = tool.printable))
                    }
                }
                items(apps, key = { it.packageName }) { app ->
                    val icon = remember(app.packageName) { activity.packageManager.getApplicationIcon(app.packageName).toBitmap(96, 96).asImageBitmap() }
                    LauncherCard(app.label, icon = { Image(icon, null, modifier = Modifier.size(48.dp)) }) {
                        policy.prepareStudyAppLaunch(app.packageName)
                        activity.packageManager.getLaunchIntentForPackage(app.packageName)?.let { launch ->
                            // A new task keeps the external app out of this
                            // locked task; its package stays allowlisted.
                            activity.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StudyToolIcon(iconKey: String) {
    when (iconKey) {
        "game_24" -> Image(
            painterResource(R.drawable.cyeam_game_24),
            null,
            modifier = Modifier.size(56.dp),
            contentScale = ContentScale.Fit,
        )
        "sudoku" -> Image(
            painterResource(R.drawable.cyeam_game_sudoku),
            null,
            modifier = Modifier.size(56.dp),
            contentScale = ContentScale.Fit,
        )
        "calculate" -> Icon(Icons.Outlined.Calculate, null, modifier = Modifier.size(52.dp), tint = MaterialTheme.colorScheme.primary)
        "pinyin" -> Icon(Icons.Outlined.EditNote, null, modifier = Modifier.size(52.dp), tint = MaterialTheme.colorScheme.primary)
        "dictionary" -> Icon(Icons.AutoMirrored.Outlined.ManageSearch, null, modifier = Modifier.size(52.dp), tint = MaterialTheme.colorScheme.primary)
        "templates" -> Icon(Icons.Outlined.Description, null, modifier = Modifier.size(52.dp), tint = MaterialTheme.colorScheme.primary)
        "reading" -> Icon(Icons.Outlined.RecordVoiceOver, null, modifier = Modifier.size(52.dp), tint = MaterialTheme.colorScheme.primary)
        else -> Icon(Icons.Outlined.Apps, null, modifier = Modifier.size(52.dp), tint = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun LauncherCard(label: String, icon: @Composable () -> Unit, onClick: () -> Unit) {
    Card(onClick = onClick, shape = RoundedCornerShape(24.dp), modifier = Modifier.height(150.dp)) {
        Column(Modifier.fillMaxSize().padding(18.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            icon()
            Spacer(Modifier.height(8.dp))
            Text(label, fontSize = 18.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
        }
    }
}
