package com.homeworkbuddy

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val TableHeader = Color(0xFFE3F2E9)
private val TableBackground = Color(0xFFEFF8F3)
private val TableDivider = Color(0xFFC9DFD2)
private val TableInk = Color(0xFF28463B)
private val TableMuted = Color(0xFF4B6D5D)
private val TableDateFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

private val tableHeaderResIds = listOf(
    R.string.table_header_title,
    R.string.table_header_estimated,
    R.string.table_header_actual,
    R.string.table_header_type,
    R.string.table_header_progress,
    R.string.table_header_grade,
    R.string.table_header_planned_start,
    R.string.table_header_actual_complete,
    R.string.table_header_due,
    R.string.table_header_updated,
)
private val standardProgressLists = setOf("待完成", "待改错", "已完成", "已改错")
private val columnWeights = listOf(18f, 10f, 10f, 9f, 10f, 7f, 14f, 14f, 14f, 14f)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HomeworkTable(
    modifier: Modifier,
    tasks: List<HomeworkTask>,
    date: LocalDate,
    onSelect: (HomeworkTask) -> Unit,
) {
    var progress by rememberSaveable { mutableStateOf(TaskProgressFilter.ALL) }
    var subject by rememberSaveable { mutableStateOf<HomeworkSubject?>(null) }
    var progressExpanded by remember { mutableStateOf(false) }
    var subjectExpanded by remember { mutableStateOf(false) }
    val progressTasks = tasks.filter { progress.includes(it.tableGroup) }
    val visibleTasks = progressTasks.filter { subject == null || HomeworkSubject.fromTitle(it.title) == subject }
    val listState = rememberLazyListState()
    val hasRunningTasks = visibleTasks.any { it.tableStartedAt != null }
    var nowSeconds by remember { mutableLongStateOf(System.currentTimeMillis() / 1_000) }
    LaunchedEffect(hasRunningTasks) {
        if (!hasRunningTasks) return@LaunchedEffect
        while (true) {
            nowSeconds = System.currentTimeMillis() / 1_000
            delay(1_000)
        }
    }
    LaunchedEffect(date, progress, subject, visibleTasks.firstOrNull()?.id) { listState.scrollToItem(0) }

    Column(modifier) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                stringResource(R.string.table_title_count, visibleTasks.size),
                modifier = Modifier.align(Alignment.CenterVertically),
                fontSize = 20.sp,
                fontWeight = FontWeight.Medium,
            )
            Row(Modifier.align(Alignment.CenterVertically)) {
                Box {
                    TextButton(onClick = { progressExpanded = true }) {
                        Text(stringResource(progress.labelRes))
                        Icon(Icons.Outlined.ArrowDropDown, stringResource(R.string.table_filter_progress_desc))
                    }
                    DropdownMenu(expanded = progressExpanded, onDismissRequest = { progressExpanded = false }) {
                        TaskProgressFilter.entries.forEach { option ->
                            DropdownMenuItem(
                                text = { Text(stringResource(option.labelRes)) },
                                onClick = { progress = option; progressExpanded = false },
                            )
                        }
                    }
                }
                Box {
                    TextButton(onClick = { subjectExpanded = true }) {
                        Text(subject?.let { stringResource(it.labelRes) } ?: stringResource(R.string.table_filter_all_subjects))
                        Icon(Icons.Outlined.ArrowDropDown, stringResource(R.string.table_filter_subject_desc))
                    }
                    DropdownMenu(expanded = subjectExpanded, onDismissRequest = { subjectExpanded = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.table_filter_all_subjects_count, progressTasks.size)) },
                            onClick = { subject = null; subjectExpanded = false },
                        )
                        HomeworkSubject.entries.forEach { option ->
                            val count = progressTasks.count { HomeworkSubject.fromTitle(it.title) == option }
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.table_filter_subject_count, stringResource(option.labelRes), count)) },
                                onClick = { subject = option; subjectExpanded = false },
                            )
                        }
                    }
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val viewportWidth = maxWidth
            val tableWidth = viewportWidth.coerceAtLeast(960.dp)
            Column {
                if (viewportWidth < tableWidth) {
                    Text(stringResource(R.string.table_horizontal_scroll_hint), Modifier.padding(bottom = 6.dp), color = TableMuted, fontSize = 12.sp)
                }
                Column(Modifier.horizontalScroll(rememberScrollState()).width(tableWidth).weight(1f)) {
                    HomeworkTableRow()
                    LazyColumn(state = listState, modifier = Modifier.weight(1f)) {
                        if (visibleTasks.isEmpty()) item {
                            Text(stringResource(R.string.table_empty_filtered), Modifier.padding(16.dp), color = TableMuted)
                        }
                        visibleTasks.groupBy { it.tableSection }.forEach { (section, rows) ->
                            item(key = "section-" + section.name) {
                                Text(
                                    stringResource(section.labelRes),
                                    Modifier.fillMaxWidth().background(TableHeader).padding(horizontal = 17.dp, vertical = 7.dp),
                                    color = TableMuted,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                            items(rows, key = { it.id }) { task ->
                                val openDetailsLabel = stringResource(R.string.table_open_task_details)
                                HomeworkTableRow(
                                    task = task,
                                    nowSeconds = nowSeconds,
                                    modifier = Modifier.clickable(role = Role.Button, onClickLabel = openDetailsLabel) { onSelect(task) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeworkTableRow(
    task: HomeworkTask? = null,
    nowSeconds: Long = 0,
    modifier: Modifier = Modifier,
) {
    val header = task == null
    Row(
        Modifier.fillMaxWidth()
            .background(if (header) TableHeader else TableBackground)
            .then(modifier)
            .heightIn(min = if (header) 52.dp else 64.dp)
            .padding(horizontal = 10.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val grade = HomeworkGradeResult.parse(task?.tableCard?.gradeLabel)
        val headers = tableHeaderResIds.map { stringResource(it) }
        (task?.tableCells() ?: headers).forEachIndexed { index, value ->
            Box(Modifier.weight(columnWeights[index]).padding(horizontal = 7.dp)) {
                when {
                    task != null && index == 1 -> HomeworkEffortBadge(stringResource(R.string.minutes_format, task.estimatedEffortSeconds / 60))
                    task != null && index == 2 -> {
                        val seconds = task.tableActualEffortSeconds(nowSeconds)
                        if (seconds == null) Text("—", color = TableMuted)
                        else HomeworkEffortBadge(elapsedLabel(seconds), when {
                            seconds >= task.estimatedEffortSeconds -> Color(0xFF991B1B) to Color(0xFFFEE2E2)
                            seconds >= task.effortWarningSeconds -> Color(0xFF854D0E) to Color(0xFFFEF3C7)
                            else -> Color(0xFF1E40AF) to Color(0xFFDBEAFE)
                        })
                    }
                    task?.tableStartedAt != null && index == 4 -> Column {
                        Text(stringResource(R.string.table_started), color = TableInk, fontSize = 14.sp)
                        Text(task.tableStartedAt?.let(Instant::ofEpochSecond).tableTime().drop(5),
                            color = TableMuted, fontSize = 12.sp)
                    }
                    index == 4 && task != null && task.tableCard?.listName?.trim()?.let(standardProgressLists::contains) == true ->
                        TaskStatusPill(task.status)
                    index == 5 && grade != null -> HomeworkGradeBadge(grade, compact = true)
                    else -> {
                        val title = !header && index == 0
                        Text(
                            text = value,
                            color = if (title) TableInk else TableMuted,
                            fontSize = if (title) 16.sp else 14.sp,
                            lineHeight = 21.sp,
                            fontWeight = if (header || title) FontWeight.Medium else FontWeight.Normal,
                        )
                    }
                }
            }
        }
    }
    HorizontalDivider(color = TableDivider)
}

private fun HomeworkTask.tableCells(): List<String> {
    val card = requireNotNull(tableCard)
    return listOf(
        title,
        "",
        "",
        card.typeLabel ?: "—",
        card.listName,
        card.gradeLabel ?: "—",
        card.startAtMillis?.let(Instant::ofEpochMilli).tableTime(),
        card.completedAtMillis?.let(Instant::ofEpochMilli).tableTime(),
        Instant.ofEpochMilli(card.dueAtMillis).tableTime(),
        card.updatedAtMillis?.let(Instant::ofEpochMilli).tableTime(),
    )
}

@Composable
private fun HomeworkEffortBadge(
    text: String,
    colors: Pair<Color, Color> = Color(0xFF115E59) to Color(0xFFCCFBF1),
) {
    Text(
        text,
        modifier = Modifier.background(colors.second, RoundedCornerShape(8.dp)).padding(horizontal = 7.dp, vertical = 4.dp),
        color = colors.first,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
    )
}

private fun Instant?.tableTime(): String =
    this?.atZone(ZoneId.systemDefault())?.format(TableDateFormat) ?: "—"
