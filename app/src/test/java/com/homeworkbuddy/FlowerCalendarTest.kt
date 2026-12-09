package com.homeworkbuddy

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

class FlowerCalendarTest {
    private val today = LocalDate.of(2026, 10, 3)
    private fun task(id: String, completed: Long?) = CompletionRecord(
        taskId = id, title = "作业$id", deadlineEpochSeconds = 100,
        startedAtEpochSeconds = null, completedAtEpochSeconds = completed,
        durationSeconds = null, localAudioUri = null, attachments = emptyList(),
    )

    @Test fun allLateCompletionsEarnFlowerTodayImmediately() {
        assertEquals(DayMark.FLOWER, calculateDayMark(listOf(task("1", 200), task("2", 300)), today, today))
    }

    @Test fun mixedOnTimeAndLateCompletionsEarnFlower() {
        assertEquals(DayMark.FLOWER, calculateDayMark(listOf(task("1", 90), task("2", 200)), today, today))
    }

    @Test fun unfinishedTaskKeepsTodayPending() {
        assertEquals(DayMark.PENDING, calculateDayMark(listOf(task("1", 200), task("2", null)), today, today))
    }

    @Test fun noTasksDoesNotEarnFlower() {
        assertEquals(DayMark.NONE, calculateDayMark(emptyList(), today, today))
    }

    @Test fun pastDayUsesSameCompletionRule() {
        assertEquals(DayMark.FLOWER, calculateDayMark(listOf(task("1", 200)), today.minusDays(1), today))
        assertEquals(DayMark.BLACK, calculateDayMark(listOf(task("1", null)), today.minusDays(1), today))
    }

    @Test fun todayQueueExcludesHistoricalCorrections() {
        val todayDone = HomeworkTask("1", "语文", "今日作业", 20, LocalTime.of(19, 0), TaskStatus.COMPLETED, dueDate = today)
        val todayCorrection = HomeworkTask("2", "英语", "今日待改错", 25, LocalTime.of(19, 30), TaskStatus.NEEDS_CORRECTION, dueDate = today, isCorrection = true)
        val oldCorrection = HomeworkTask("3", "语文", "历史待改错", 15, LocalTime.of(20, 0), TaskStatus.NEEDS_CORRECTION, dueDate = today.minusDays(2), isCorrection = true)

        assertEquals(listOf(todayDone, todayCorrection), tasksDueOn(listOf(todayDone, todayCorrection, oldCorrection), today))
    }

    @Test fun workProgressNeverRegressesWhenSubmittedTaskNeedsCorrection() {
        val correction = HomeworkTask("1", "英语", "背单词", 20, LocalTime.of(19, 0), TaskStatus.NEEDS_CORRECTION, dueDate = today, isCorrection = true)
        val todo = HomeworkTask("2", "数学", "口算", 20, LocalTime.of(19, 30), TaskStatus.TODO, dueDate = today)

        val badge = calendarDayBadge(today, today, listOf(correction, todo), DayMark.PENDING)
        assertEquals(CalendarDayBadge.WorkProgress(progress = 0.5f, completedCount = 1, totalCount = 2), badge)
    }

    @Test fun allSubmittedWithPendingReviewOrCorrectionShowsFlowerProgress() {
        val graded = HomeworkTask("1", "数学", "口算", 20, LocalTime.of(19, 0), TaskStatus.COMPLETED, dueDate = today, gradeResult = HomeworkGradeResult(HomeworkGrade.EXCELLENT))
        val provisional = HomeworkTask("2", "语文", "作文", 20, LocalTime.of(19, 20), TaskStatus.COMPLETED, dueDate = today, gradeResult = HomeworkGradeResult(HomeworkGrade.GOOD, provisional = true))
        val correction = HomeworkTask("3", "英语", "背单词", 20, LocalTime.of(19, 40), TaskStatus.NEEDS_CORRECTION, dueDate = today, isCorrection = true, gradeResult = HomeworkGradeResult(HomeworkGrade.GOOD))

        val badge = calendarDayBadge(today, today, listOf(graded, provisional, correction), DayMark.FLOWER)
        assertEquals(CalendarDayBadge.FlowerProgress(progress = 1f / 3f, clearedCount = 1, totalCount = 3, hasCorrection = true), badge)
    }

    @Test fun allFormallyGradedWithoutCorrectionBecomesPurePinkFlower() {
        val done = HomeworkTask("1", "数学", "口算", 20, LocalTime.of(19, 0), TaskStatus.COMPLETED, dueDate = today, gradeResult = HomeworkGradeResult(HomeworkGrade.PERFECT))
        val corrected = HomeworkTask("2", "英语", "背单词", 20, LocalTime.of(19, 30), TaskStatus.CORRECTED, dueDate = today, gradeResult = HomeworkGradeResult(HomeworkGrade.GOOD))

        assertEquals(CalendarDayBadge.Flower, calendarDayBadge(today, today, listOf(done, corrected), DayMark.FLOWER))
        assertEquals(CalendarDayBadge.Flower, calendarDayBadge(today.minusDays(1), today, listOf(done, corrected), DayMark.FLOWER))
    }

    @Test fun pastDayWithCorrectionShowsFlowerProgressAndWithTodoShowsBlack() {
        val pastDay = today.minusDays(1)
        val graded = HomeworkTask("1", "数学", "口算", 20, LocalTime.of(19, 0), TaskStatus.COMPLETED, dueDate = pastDay, gradeResult = HomeworkGradeResult(HomeworkGrade.GOOD))
        val correction = HomeworkTask("2", "语文", "默写", 15, LocalTime.of(19, 30), TaskStatus.NEEDS_CORRECTION, dueDate = pastDay, isCorrection = true, gradeResult = HomeworkGradeResult(HomeworkGrade.GOOD))
        val todo = HomeworkTask("3", "语文", "未交", 15, LocalTime.of(20, 0), TaskStatus.TODO, dueDate = pastDay)

        assertEquals(
            CalendarDayBadge.FlowerProgress(progress = 0.5f, clearedCount = 1, totalCount = 2, hasCorrection = true),
            calendarDayBadge(pastDay, today, listOf(graded, correction), DayMark.FLOWER),
        )
        assertEquals(CalendarDayBadge.Black, calendarDayBadge(pastDay, today, listOf(graded, todo), DayMark.BLACK))
        assertEquals(CalendarDayBadge.Flower, calendarDayBadge(pastDay, today, emptyList(), DayMark.FLOWER))
    }
}
