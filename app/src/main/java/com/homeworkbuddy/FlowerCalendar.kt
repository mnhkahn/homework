package com.homeworkbuddy

import android.content.Context
import java.time.LocalDate

enum class DayMark { FLOWER, BLACK, PENDING, NONE }

/**
 * Finishing every task earns a 🌸 immediately, including late submissions.
 * Named unfinished tasks turn a past day 🖤. A day without tasks is NONE.
 */
class FlowerCalendar(context: Context) {
    private val store = CompletionHistoryStore(context)

    fun markFor(date: LocalDate): DayMark {
        val records = store.day(date)
        val namedMissing = records.filter { it.completedAtEpochSeconds == null && it.title.isNotBlank() }
        store.savedMark(date)?.let { saved ->
            // A black mark without a named missing item is not explainable and
            // must never survive as a punishment.
            if (saved == DayMark.BLACK && namedMissing.isEmpty()) {
                store.correctFinalMark(date, DayMark.FLOWER)
                return DayMark.FLOWER
            }
            return saved
        }
        return calculateDayMark(records, date, LocalDate.now()).also { mark ->
            if (mark == DayMark.FLOWER || mark == DayMark.BLACK) store.saveFinalMark(date, mark)
        }
    }

    /** Monday through Sunday of the current week. */
    fun currentWeek(): List<Pair<LocalDate, DayMark>> = weekOf(LocalDate.now())

    fun weekOf(date: LocalDate): List<Pair<LocalDate, DayMark>> {
        val monday = calendarWeekStart(date)
        return (0L..6L).map { offset -> monday.plusDays(offset).let { it to markFor(it) } }
    }
}

internal fun tasksDueOn(tasks: List<HomeworkTask>, date: LocalDate): List<HomeworkTask> =
    tasks.filter { it.dueDate == date }

/** Once submitted, a task never regresses in completion progress even if sent back for correction. */
internal val HomeworkTask.hasSubmittedOnce: Boolean
    get() = status.isSubmitted || status == TaskStatus.NEEDS_CORRECTION || isCorrection || tableCard?.submitted == true

internal val HomeworkTask.effectiveGradeResult: HomeworkGradeResult?
    get() = gradeResult ?: HomeworkGradeResult.parse(tableCard?.gradeLabel)

/** Formally graded (non-provisional) and currently submitted with no pending correction. */
internal val HomeworkTask.isReviewCleared: Boolean
    get() = status.isSubmitted && !isCorrection && effectiveGradeResult?.let { !it.provisional } == true

sealed interface CalendarDayBadge {
    data object None : CalendarDayBadge
    data object Black : CalendarDayBadge
    data object Flower : CalendarDayBadge
    data class WorkProgress(val progress: Float, val completedCount: Int, val totalCount: Int) : CalendarDayBadge
    data class FlowerProgress(val progress: Float, val clearedCount: Int, val totalCount: Int, val hasCorrection: Boolean) : CalendarDayBadge
}

internal fun calendarDayBadge(
    date: LocalDate,
    today: LocalDate,
    dayTasks: List<HomeworkTask>,
    fallbackMark: DayMark,
    activeElapsedSeconds: Int = 0,
): CalendarDayBadge {
    if (dayTasks.isEmpty()) {
        return when (fallbackMark) {
            DayMark.FLOWER -> CalendarDayBadge.Flower
            DayMark.BLACK -> CalendarDayBadge.Black
            else -> CalendarDayBadge.None
        }
    }
    val totalCount = dayTasks.size
    val submittedOnceCount = dayTasks.count { it.hasSubmittedOnce }
    if (submittedOnceCount == totalCount) {
        val clearedCount = dayTasks.count { it.isReviewCleared }
        if (clearedCount == totalCount) return CalendarDayBadge.Flower
        val hasCorrection = dayTasks.any { it.status == TaskStatus.NEEDS_CORRECTION || it.isCorrection }
        return CalendarDayBadge.FlowerProgress(
            progress = (clearedCount.toFloat() / totalCount).coerceIn(0f, 1f),
            clearedCount = clearedCount,
            totalCount = totalCount,
            hasCorrection = hasCorrection,
        )
    }
    if (date.isBefore(today)) return CalendarDayBadge.Black
    if (date.isAfter(today)) return CalendarDayBadge.None
    val estimatedSeconds = dayTasks.sumOf { it.estimatedMinutes.coerceAtLeast(0) * 60 }
    val completedSeconds = dayTasks.filter { it.hasSubmittedOnce }
        .sumOf { it.estimatedMinutes.coerceAtLeast(0) * 60 }
    val elapsedSeconds = (completedSeconds + activeElapsedSeconds.coerceAtLeast(0)).coerceAtMost(estimatedSeconds)
    val progress = if (estimatedSeconds > 0) {
        (elapsedSeconds.toFloat() / estimatedSeconds).coerceIn(0f, 1f)
    } else {
        (submittedOnceCount.toFloat() / totalCount).coerceIn(0f, 1f)
    }
    return CalendarDayBadge.WorkProgress(
        progress = progress,
        completedCount = submittedOnceCount,
        totalCount = totalCount,
    )
}

internal fun allHomeworkCompleted(records: List<CompletionRecord>): Boolean =
    records.isNotEmpty() && records.all { it.completedAtEpochSeconds != null }

internal fun calculateDayMark(records: List<CompletionRecord>, date: LocalDate, today: LocalDate): DayMark = when {
    records.isEmpty() -> DayMark.NONE
    allHomeworkCompleted(records) -> DayMark.FLOWER
    date.isBefore(today) && records.any { it.completedAtEpochSeconds == null && it.title.isNotBlank() } -> DayMark.BLACK
    date.isBefore(today) -> DayMark.FLOWER
    else -> DayMark.PENDING
}
