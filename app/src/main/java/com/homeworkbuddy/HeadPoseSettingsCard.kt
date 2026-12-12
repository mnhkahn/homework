package com.homeworkbuddy

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HeadPoseSettingsCard() {
    val context = LocalContext.current
    val store = remember { HeadPoseSettings(context) }
    val initial = remember { store.load() }
    var pitchMin by rememberSaveable { mutableStateOf(initial.pitchMin.toString()) }
    var pitchMax by rememberSaveable { mutableStateOf(initial.pitchMax.toString()) }
    var yawMin by rememberSaveable { mutableStateOf(initial.yawMin.toString()) }
    var yawMax by rememberSaveable { mutableStateOf(initial.yawMax.toString()) }
    var distanceMin by rememberSaveable { mutableStateOf(initial.distanceMin.toString()) }
    var distanceMax by rememberSaveable { mutableStateOf(initial.distanceMax.toString()) }
    var trigger by rememberSaveable { mutableStateOf(initial.triggerSeconds.toString()) }
    var recovery by rememberSaveable { mutableStateOf(initial.recoverySeconds.toString()) }
    var sound by rememberSaveable { mutableStateOf(initial.sound) }
    var message by remember { mutableStateOf<String?>(null) }
    Card(shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.pose_settings_title), fontSize = 21.sp)
            Text(stringResource(R.string.pose_settings_desc), fontSize = 14.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PoseRange(stringResource(R.string.pose_settings_pitch_range), pitchMin, { pitchMin = it }, pitchMax, { pitchMax = it })
                PoseRange(stringResource(R.string.pose_settings_yaw_range), yawMin, { yawMin = it }, yawMax, { yawMax = it })
                PoseRange(stringResource(R.string.pose_settings_distance_range), distanceMin, { distanceMin = it }, distanceMax, { distanceMax = it })
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(trigger, { trigger = it }, label = { Text(stringResource(R.string.pose_settings_trigger_sec)) }, singleLine = true, modifier = Modifier.width(160.dp))
                OutlinedTextField(recovery, { recovery = it }, label = { Text(stringResource(R.string.pose_settings_recovery_sec)) }, singleLine = true, modifier = Modifier.width(160.dp))
                Row { Checkbox(sound, { sound = it }); Text(stringResource(R.string.pose_settings_voice_toggle), Modifier.padding(top = 12.dp)) }
            }
            Text(stringResource(R.string.pose_settings_limits_hint), fontSize = 12.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = {
                    val values = listOf(pitchMin, pitchMax, yawMin, yawMax, distanceMin, distanceMax).map { it.trim().toFloatOrNull() }
                    val t = trigger.trim().toIntOrNull(); val r = recovery.trim().toIntOrNull()
                    val value = if (values.all { it != null } && t != null && r != null) HeadPoseLimits(values[0]!!, values[1]!!, values[2]!!, values[3]!!, values[4]!!, values[5]!!, t, r, sound) else null
                    if (value == null || !value.valid()) message = context.getString(R.string.pose_settings_invalid)
                    else { store.save(value); message = context.getString(R.string.pose_settings_saved) }
                }) { Text(stringResource(R.string.pose_settings_save)) }
                OutlinedButton(onClick = {
                    val d = HeadPoseLimits(); store.save(d)
                    pitchMin = d.pitchMin.toString(); pitchMax = d.pitchMax.toString()
                    yawMin = d.yawMin.toString(); yawMax = d.yawMax.toString()
                    distanceMin = d.distanceMin.toString(); distanceMax = d.distanceMax.toString()
                    trigger = d.triggerSeconds.toString(); recovery = d.recoverySeconds.toString(); sound = d.sound
                    message = context.getString(R.string.pose_settings_restored)
                }) { Text(stringResource(R.string.pose_settings_restore)) }
                OutlinedButton(onClick = { store.resetBaseline(); message = context.getString(R.string.pose_settings_baseline_reset) }) { Text(stringResource(R.string.pose_settings_recalibrate)) }
            }
            Text(stringResource(R.string.pose_settings_baseline_hint), fontSize = 12.sp)
            message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
        }
    }
}

@Composable
private fun PoseRange(title: String, min: String, onMin: (String) -> Unit, max: String, onMax: (String) -> Unit) {
    Column {
        Text(title)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(min, onMin, label = { Text(stringResource(R.string.pose_settings_min)) }, singleLine = true, modifier = Modifier.width(105.dp))
            OutlinedTextField(max, onMax, label = { Text(stringResource(R.string.pose_settings_max)) }, singleLine = true, modifier = Modifier.width(105.dp))
        }
    }
}
