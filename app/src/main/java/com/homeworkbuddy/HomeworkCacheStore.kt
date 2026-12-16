package com.homeworkbuddy

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime

/**
 * A small read-through cache for the child-facing home screen. Trello remains
 * authoritative: cached cards are shown immediately, then replaced by the
 * next automatic network refresh.
 */
class HomeworkCacheStore(context: Context) {
    private val prefs = PlayDemo.preferences(context, "homework_task_cache")

    fun todayTasks(): List<HomeworkTask> = tasksFor("today", LocalDate.now().toString())

    fun saveToday(tasks: List<HomeworkTask>) = save("today", LocalDate.now().toString(), tasks)

    fun weekTasks(): List<HomeworkTask> = tasksFor("week", LocalDate.now().with(java.time.DayOfWeek.MONDAY).toString())

    fun saveWeek(tasks: List<HomeworkTask>) = save("week", LocalDate.now().with(java.time.DayOfWeek.MONDAY).toString(), tasks)

    fun tableTasks(bindingId: String?): List<HomeworkTask> =
        bindingId?.let { tasksFor("table", it) }.orEmpty()

    fun saveTable(bindingId: String, tasks: List<HomeworkTask>) = save("table", bindingId, tasks)

    private fun tasksFor(prefix: String, expectedDate: String): List<HomeworkTask> {
        if (prefs.getString("${prefix}_date", null) != expectedDate) return emptyList()
        val stored = prefs.getString("${prefix}_tasks", null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(stored)
            (0 until array.length()).map { index -> decode(array.getJSONObject(index)) }
        }.getOrElse { emptyList() }
    }

    private fun save(prefix: String, date: String, tasks: List<HomeworkTask>) {
        val values = JSONArray().also { array -> tasks.forEach { task -> array.put(encode(task)) } }
        prefs.edit().putString("${prefix}_date", date).putString("${prefix}_tasks", values.toString()).apply()
    }

    internal fun encode(task: HomeworkTask) = JSONObject().apply {
        put("id", task.id)
        put("subject", task.subject)
        put("title", task.title)
        put("estimated_minutes", task.estimatedMinutes)
        put("deadline", task.deadline.toString())
        put("status", task.status.name)
        put("photo_path", task.photoPath)
        put("photo_urls", JSONArray(task.photoUrls))
        put("attachments", JSONArray().also { attachments -> task.attachments.forEach { attachment -> attachments.put(JSONObject().put("url", attachment.url).put("name", attachment.name).put("mime_type", attachment.mimeType)) } })
        put("due_date", task.dueDate.toString())
        put("started_at", task.startedAtEpochSeconds)
        put("completed_at", task.completedAtEpochSeconds)
        put("updated_at", task.updatedAtEpochSeconds)
        put("trello_last_activity_at", task.trelloLastActivityAtMillis)
        put("type", task.type.name)
        put("task", task.task)
        put("link", task.link)
        put("description", task.description)
        put("requirements", task.requirements)
        put("is_correction", task.isCorrection)
        put("grade_result", task.gradeResult?.fieldValue)
        put("scheduled_start", task.scheduledStartEpochSeconds)
        put("scheduled_due", task.scheduledDueEpochSeconds)
        put("explicit_estimated_minutes", task.explicitEstimatedMinutes)
        task.tableCard?.let { card ->
            put("table_card", JSONObject()
                .put("list", card.listName)
                .put("start", card.startAtMillis)
                .put("due", card.dueAtMillis)
                .put("due_complete", card.dueComplete)
                .put("type", card.typeLabel)
                .put("grade", card.gradeLabel)
                .put("completed", card.completedAtMillis)
                .put("updated", card.updatedAtMillis))
        }
    }

    internal fun decode(value: JSONObject): HomeworkTask {
        val description = value.optString("description").ifBlank { null }
        val subject = value.optString("subject").takeIf { it.isNotBlank() && it != "作业" }
            ?: description?.let(HomeworkTaskDetails::subject)
            ?: "作业"
        return HomeworkTask(
            id = value.getString("id"),
            subject = subject,
            title = value.optString("title", "作业"),
        estimatedMinutes = value.optInt("estimated_minutes", 20),
        deadline = LocalTime.parse(value.getString("deadline")),
        status = value.optString("status").let { runCatching { TaskStatus.valueOf(it) }.getOrDefault(TaskStatus.TODO) },
        photoPath = value.optString("photo_path").ifBlank { null },
        photoUrls = value.optJSONArray("photo_urls")?.let { array ->
            (0 until array.length()).mapNotNull { index -> array.optString(index).ifBlank { null } }
        } ?: emptyList(),
        attachments = value.optJSONArray("attachments")?.let { array ->
            (0 until array.length()).mapNotNull { index -> array.optJSONObject(index)?.let { attachment ->
                attachment.optString("url").ifBlank { null }?.let { url -> HomeworkAttachment(url, attachment.optString("name"), attachment.optString("mime_type")) }
            } }
        } ?: emptyList(),
        dueDate = value.optString("due_date").let { runCatching { LocalDate.parse(it) }.getOrDefault(LocalDate.now()) },
        startedAtEpochSeconds = value.optLong("started_at").takeIf { it > 0 },
        completedAtEpochSeconds = value.optLong("completed_at").takeIf { it > 0 },
        updatedAtEpochSeconds = value.optLong("updated_at").takeIf { it > 0 },
        trelloLastActivityAtMillis = value.optLong("trello_last_activity_at").takeIf { it > 0 },
        type = value.optString("type").let { runCatching { HomeworkTaskType.valueOf(it) }.getOrDefault(HomeworkTaskType.NORMAL) },
        task = value.optString("task").ifBlank { null },
        link = value.optString("link").ifBlank { null },
        description = description,
        requirements = value.optString("requirements").ifBlank { null }
            ?: description?.let(HomeworkTaskDetails::requirements),
        isCorrection = value.optBoolean("is_correction"),
        gradeResult = HomeworkGradeResult.parse(value.optString("grade_result")),
        scheduledStartEpochSeconds = value.optLong("scheduled_start").takeIf { it > 0 },
        scheduledDueEpochSeconds = value.optLong("scheduled_due").takeIf { it > 0 },
        explicitEstimatedMinutes = value.optInt("explicit_estimated_minutes").takeIf { it in 1..180 },
        tableCard = value.optJSONObject("table_card")?.let { card ->
            HomeworkTableCard(
                card.getString("list"), card.optLong("start").takeUnless { card.isNull("start") },
                card.getLong("due"), card.optBoolean("due_complete"),
                card.optString("type").ifEmpty { null }, card.optString("grade").ifEmpty { null },
                card.optLong("completed").takeUnless { card.isNull("completed") },
                card.optLong("updated").takeUnless { card.isNull("updated") },
            )
        },
    ).let { task ->
        when (task.type) {
            HomeworkTaskType.WORD_MEMORIZATION -> task.copy(link = HomeworkTaskDetails.restoreVocabularyLink(task))
            HomeworkTaskType.ENGLISH_READING -> if (task.link == null && task.description != null) {
                val details = HomeworkTaskDetails.fromDescription(task.description)
                if (details.type == task.type && details.link != null) task.copy(task = details.task, link = details.link)
                else task
            } else task
            else -> task
        }
    }
    }
}
