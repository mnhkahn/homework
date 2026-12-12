package com.homeworkbuddy

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal fun poseAngleLabel(pitch: Float?): String = pitch?.let { String.format(Locale.CHINA, "%+.1f°", it) } ?: "—"

@Composable
internal fun HeadPoseHistoryDialog(store: HeadPoseHistoryStore, today: LocalDate, onDismiss: () -> Unit) {
    val dates = (store.dates() + today).distinct().sortedDescending()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pose_history_title)) },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 440.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Text(stringResource(R.string.pose_history_rule_1), style = MaterialTheme.typography.bodySmall)
                    Text(stringResource(R.string.pose_history_rule_2), style = MaterialTheme.typography.bodySmall)
                }
                dates.forEach { date ->
                    val day = store.day(date)
                    item(key = "day-$date") {
                        HorizontalDivider(Modifier.padding(vertical = 8.dp))
                        Text(if (date == today) stringResource(R.string.date_today_suffix, date.toString()) else date.toString(), fontWeight = FontWeight.Bold)
                        Text(stringResource(R.string.pose_history_day_summary, day.reminders.size, poseAngleLabel(day.minimumPitch)))
                        if (day.minimumPitch == null) Text(stringResource(R.string.pose_history_no_data))
                        else if (day.reminders.isEmpty()) Text(stringResource(R.string.pose_history_no_reminders))
                    }
                    items(day.reminders.sortedByDescending { it.remindedAtMillis }, key = { "$date-${it.id}" }) { record ->
                        val time = Instant.ofEpochMilli(record.remindedAtMillis).atZone(ZoneId.systemDefault())
                            .format(DateTimeFormatter.ofPattern("HH:mm:ss"))
                        Text(stringResource(R.string.pose_history_item, time, poseAngleLabel(record.minimumPitch), poseAngleLabel(record.threshold)), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

@Composable
internal fun HeadPoseHistoryCard() {
    val context = LocalContext.current
    val store = remember(context) { HeadPoseHistoryStore(context) }
    var today by remember { mutableStateOf(LocalDate.now()) }
    var day by remember { mutableStateOf(store.day(today)) }
    var showHistory by remember { mutableStateOf(false) }
    LaunchedEffect(store) {
        while (true) {
            today = LocalDate.now()
            day = store.day(today)
            delay(1_000)
        }
    }
    Card {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.pose_history_title), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.pose_history_today_summary, day.reminders.size, poseAngleLabel(day.minimumPitch)))
            Text(stringResource(R.string.pose_history_card_hint), style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { showHistory = true }) { Text(stringResource(R.string.pose_history_view_button)) }
        }
    }
    if (showHistory) HeadPoseHistoryDialog(store, today) { showHistory = false }
}
