package com.homeworkbuddy

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.webkit.MimeTypeMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.OffsetDateTime
import java.time.LocalDate
import java.time.DayOfWeek
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID

internal const val MAX_HOMEWORK_PHOTOS = 10

data class TrelloOption(val id: String, val name: String)

/** Thrown when Trello rejects the stored token (HTTP 401); the parent must re-authorize. */
class AuthorizationExpiredException(message: String) : IllegalStateException(message)
private class TrelloHttpException(val status: Int, message: String) : IllegalStateException(message)

/**
 * Trello is the source of truth for homework.  This client talks to Trello from
 * the tablet; the user's token never passes through cyeam.com.
 */
class HomeworkApi(private val context: Context) {
    private val demo = if (PlayDemo.enabled(context)) PlayDemo(context) else null
    private val correctedListMutex = Mutex()
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val token: String? get() = prefs.getString(TOKEN, null)?.let(DeviceTokenCipher::decrypt)
    val hasAuthorization get() = token != null
    internal val tableBindingId: String? get() = if (demo != null) PlayDemo.BINDING_ID else prefs.getString(TODO_LIST, null)
    val isConnected get() = demo != null || (token != null && prefs.contains(TODO_LIST) && prefs.contains(DONE_LIST) && !prefs.getBoolean(VERIFY_BINDING, false))

    fun openAuthorization() {
        val url = Uri.Builder()
            .scheme("https").authority("trello.com").appendPath("1").appendPath("authorize")
            .appendQueryParameter("expiration", "never")
            .appendQueryParameter("scope", "read,write")
            .appendQueryParameter("response_type", "token")
            .appendQueryParameter("name", "作业小伙伴")
            .appendQueryParameter("key", BuildConfig.TRELLO_API_KEY)
        if (!BuildConfig.PLAY_DISTRIBUTION) {
            url.appendQueryParameter("callback_method", "fragment")
                .appendQueryParameter("return_url", CALLBACK_URL)
        }
        context.startActivity(Intent(Intent.ACTION_VIEW, url.build()))
    }

    fun importParentAuthorization(value: String) {
        check(BuildConfig.PLAY_DISTRIBUTION)
        val token = value.trim()
        require(token.matches(Regex("[a-zA-Z0-9_-]{32,256}"))) { "请粘贴 Trello 授权页显示的授权码" }
        storeAuthorization(context, token)
    }

    suspend fun boards(): List<TrelloOption> {
        if (!BuildConfig.PLAY_DISTRIBUTION) return options("/members/me/boards?fields=id,name")
        val boards = requestArray("GET", "/members/me/boards?filter=open&fields=id,name,prefs")
        return (0 until boards.length()).mapNotNull { index ->
            val board = boards.getJSONObject(index)
            if (board.optJSONObject("prefs")?.optString("permissionLevel") == "private") {
                TrelloOption(board.getString("id"), board.getString("name"))
            } else null
        }
    }

    suspend fun initialize(boardId: String) {
        if (BuildConfig.PLAY_DISTRIBUTION) requirePrivateBoard(boardId)
        val lists = options("/boards/${segment(boardId)}/lists?fields=id,name&filter=open").toMutableList()
        suspend fun listNamed(name: String): TrelloOption {
            return lists.firstOrNull { it.name == name } ?: createList(boardId, name).also(lists::add)
        }
        val todo = listNamed(TODO_LIST_NAME)
        val done = listNamed(DONE_LIST_NAME)
        val correction = listNamed(CORRECTION_LIST_NAME)
        val corrected = listNamed(CORRECTED_LIST_NAME)
        prefs.edit().putString(BOARD, boardId).putString(TODO_LIST, todo.id).putString(DONE_LIST, done.id).putString(CORRECTION_LIST, correction.id).putString(CORRECTED_LIST, corrected.id).remove(VERIFY_BINDING).apply()
    }

    private suspend fun isPrivateBoard(boardId: String): Boolean {
        val board = request("GET", "/boards/${segment(boardId)}?fields=prefs")
        return board.optJSONObject("prefs")?.optString("permissionLevel") == "private"
    }

    private suspend fun requirePrivateBoard(boardId: String? = prefs.getString(BOARD, null)) {
        if (BuildConfig.PLAY_DISTRIBUTION) {
            check(boardId != null && isPrivateBoard(boardId)) { "请家长将 Trello 作业看板设为私有" }
        }
    }

    /** Keep the board binding when a token expires or is revoked. */
    fun clearAuthorization() = prefs.edit().remove(TOKEN).putBoolean(VERIFY_BINDING, true).apply()

    /** Check the old board and list IDs using the new account before reusing them. */
    suspend fun restoreBinding(): Boolean {
        val todo = prefs.getString(TODO_LIST, null) ?: return false
        val done = prefs.getString(DONE_LIST, null) ?: return false
        return try {
            val board = request("GET", "/lists/${segment(todo)}?fields=idBoard").optString("idBoard")
            if (board.isBlank()) return false
            if (BuildConfig.PLAY_DISTRIBUTION && !isPrivateBoard(board)) return false
            val lists = options("/boards/${segment(board)}/lists?fields=id,name&filter=open")
            val saved = mapOf(
                TODO_LIST_NAME to todo,
                DONE_LIST_NAME to done,
                CORRECTION_LIST_NAME to prefs.getString(CORRECTION_LIST, null),
                CORRECTED_LIST_NAME to prefs.getString(CORRECTED_LIST, null),
            )
            if (!savedBindingMatches(saved, lists)) return false
            prefs.edit().putString(BOARD, board).remove(VERIFY_BINDING).apply()
            true
        } catch (_: AuthorizationExpiredException) {
            // An inaccessible old list may also return 401. The caller checks
            // the token separately when loading the account's boards.
            false
        } catch (error: TrelloHttpException) {
            if (error.status == 403 || error.status == 404) false else throw error
        }
    }

    private val activityStore = HomeworkActivityStore(context)
    private val activitySyncMutex = Mutex()

    /** Stable event IDs make retries safe after a successful request whose reply was lost. */
    suspend fun syncActivity() = activitySyncMutex.withLock {
        if (demo != null) return@withLock
        val pending = activityStore.pending()
        if (pending.isNotEmpty()) requirePrivateBoard()
        for (event in pending) {
            val heading = if (event.optString("event") == "started") "开始做作业" else "作业完成"
            val comment = "$heading\n[homework-activity:v1]\n$event"
            postSubmissionComment(event.getString("task_id"), comment, retry = true)
            activityStore.markSynced(event.getString("id"))
        }
    }

    suspend fun todayTasks(): List<HomeworkTask> {
        demo?.let { return it.tasks().map(activityStore::restore) }
        // The 待完成 list is the parent's current-day queue.  Do not use a
        // mutable Trello due date to discard its cards: changing a deadline
        // must never make today's homework disappear from the tablet.
        val todo = cards(prefs.getString(TODO_LIST, "") ?: "", TaskStatus.TODO)
        val done = cards(prefs.getString(DONE_LIST, "") ?: "", TaskStatus.COMPLETED)
            .filter { task -> task.completedAtEpochSeconds?.let(::dateAt) == LocalDate.now() }
        val corrected = correctedTasks().filter { it.dueDate == LocalDate.now(HOMEWORK_ZONE) || it.completedAtEpochSeconds?.let(::dateAt) == LocalDate.now(HOMEWORK_ZONE) }
        return (correctionTasks() + todo + done + corrected).distinctBy { it.id }.sortedBy { it.deadline }
    }

    /** Fast path for the home screen: the 待完成 list is today's live queue. */
    suspend fun activeTasks(): List<HomeworkTask> {
        demo?.let { return it.tasks().map(activityStore::restore) }
        val today = LocalDate.now(HOMEWORK_ZONE)
        // Trello card IDs are independent random values, so they cannot
        // identify a "第 N 天" batch. The due date is the authoritative
        // school-day field.  Read today's completed cards too so their
        // attachments remain available from the home-screen task list.
        val todo = cards(prefs.getString(TODO_LIST, "") ?: "", TaskStatus.TODO, dueOn = today)
        val done = cards(prefs.getString(DONE_LIST, "") ?: "", TaskStatus.COMPLETED, dueOn = today)
            .filter { task -> task.completedAtEpochSeconds?.let(::dateAt) == today }
        val corrected = correctedTasks(dueOn = today)
        return (correctionTasks(dueOn = today) + todo + done + corrected).distinctBy { it.id }
            .sortedBy { it.deadline }
    }

    /** All open future assignments, independent of the currently displayed calendar week. */
    suspend fun reminderTasks(): List<HomeworkTask> =
        if (demo != null) emptyList() else (cards(prefs.getString(TODO_LIST, "") ?: "", TaskStatus.TODO) + correctionTasks()).distinctBy { it.id }

    /** Requested Mon–Sun, including completion dates for the reward history. */
    suspend fun weekTasks(date: LocalDate = LocalDate.now(HOMEWORK_ZONE)): List<HomeworkTask> {
        demo?.let {
            val tasks = it.tasks().map(activityStore::restore).filter { task -> calendarWeekStart(task.dueDate) == calendarWeekStart(date) }
            return tasks
        }
        val todo = cards(prefs.getString(TODO_LIST, "") ?: "", TaskStatus.TODO)
        val done = cards(prefs.getString(DONE_LIST, "") ?: "", TaskStatus.COMPLETED) + correctedTasks()
        val monday = calendarWeekStart(date)
        val sunday = monday.plusDays(6)
        return (correctionTasks().filter { it.dueDate in monday..sunday } + todo.filter { it.dueDate in monday..sunday } + done.filter { task ->
            task.dueDate in monday..sunday || task.completedAtEpochSeconds?.let(::dateAt) in monday..sunday
        })
            .sortedWith(compareBy<HomeworkTask> { it.dueDate }.thenBy { it.deadline })
    }

    /** Fast calendar source for scheduled work; it must not wait for historical actions. */
    suspend fun weekScheduledTasks(date: LocalDate = LocalDate.now(HOMEWORK_ZONE)): List<HomeworkTask> {
        demo?.let {
            val tasks = it.tasks().map(activityStore::restore).filter { task -> calendarWeekStart(task.dueDate) == calendarWeekStart(date) }
            return tasks.filterNot { it.status.isSubmitted }
        }
        val monday = calendarWeekStart(date)
        val sunday = monday.plusDays(6)
        return (correctionTasks() + cards(prefs.getString(TODO_LIST, "") ?: "", TaskStatus.TODO))
            .filter { it.dueDate in monday..sunday }
            .sortedWith(compareBy<HomeworkTask> { it.dueDate }.thenBy { it.deadline })
    }

    suspend fun submit(
        taskId: String,
        attachments: List<Uri>,
        isOvertime: Boolean,
        submissionId: String,
        isCorrection: Boolean = false,
        photoNamePrefix: String? = null,
        previewRequirements: String? = null,
        retry: Boolean = false,
    ) = withContext(Dispatchers.IO) {
        check(attachments.isNotEmpty()) { "需要先拍照或录音再提交作业" }
        if (demo != null) {
            demo.complete(taskId)
            return@withContext
        }
        requirePrivateBoard()
        // Trello is the durable record. Submission IDs make attachment retries
        // idempotent: a retry after a partial upload never adds another attachment.
        isOvertime.hashCode()
        val existingNames = attachmentNames(taskId)
        val uploadedAudioNames = mutableListOf<String>()
        attachments.take(MAX_HOMEWORK_PHOTOS).forEachIndexed { index, attachment ->
            val (name, mimeType) = attachmentMetadata(attachment, submissionId, index, photoNamePrefix)
            if (name !in existingNames) {
                attachFile(taskId, attachment, name, mimeType)
                if (mimeType.startsWith("audio/")) uploadedAudioNames += name
            }
        }
        // The comment makes the media type obvious in the Trello activity log.
        // It is best-effort: an uploaded attachment still must not block a child
        // from completing homework merely because a comment request times out.
        if (uploadedAudioNames.isNotEmpty()) runCatching {
            request("POST", "/cards/${segment(taskId)}/actions/comments", mapOf("text" to "已上传音频作业附件：${uploadedAudioNames.joinToString("、")}"))
        }
        if (isCorrection) postSubmissionComment(taskId, "作业订正提交：$submissionId", retry)
        finishSubmission(taskId, isCorrection, previewRequirements)
    }

    /** Stores a child's written answer in the card activity before completing it. */
    suspend fun submitText(
        taskId: String,
        text: String,
        isCorrection: Boolean,
        submissionId: String,
        retry: Boolean = false,
        previewRequirements: String? = null,
    ) = withContext(Dispatchers.IO) {
        require(text.isNotBlank()) { "请先输入文字内容" }
        if (demo != null) {
            demo.complete(taskId)
            return@withContext
        }
        requirePrivateBoard()
        val heading = if (isCorrection) "作业订正文字提交：" else "作业文字提交："
        val comment = "$heading\n${text.trim()}\n\n提交编号：$submissionId"
        postSubmissionComment(taskId, comment, retry)
        finishSubmission(taskId, isCorrection, previewRequirements)
    }

    /** Marks a task complete without uploading a local-only recording. */
    suspend fun completeWithoutAttachment(taskId: String, isCorrection: Boolean = false) = withContext(Dispatchers.IO) {
        if (demo != null) {
            demo.complete(taskId)
        } else {
            requirePrivateBoard()
            finishSubmission(taskId, isCorrection, previewRequirements = null)
        }
    }

    private suspend fun finishSubmission(taskId: String, isCorrection: Boolean, previewRequirements: String?) {
        val cardPath = "/cards/${segment(taskId)}"
        val targetList = if (isCorrection) correctedListId() else requiredDoneList()
        if (previewRequirements != null) {
            val latest = request("GET", "$cardPath?fields=desc").getString("desc")
            val updated = HomeworkTaskDetails.withPreviewRequirements(latest, previewRequirements)
            if (updated != latest) {
                val body = JSONObject().put("idList", targetList).put("dueComplete", true).put("desc", updated)
                request("PUT", cardPath, body = body)
                return
            }
        }
        request("PUT", cardPath, mapOf("idList" to targetList, "dueComplete" to "true"))
    }

    /** Downloads a Trello attachment through its authenticated download endpoint. */
    suspend fun loadPhoto(url: String): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            val source = Uri.parse(url)
            val parts = source.pathSegments
            val cardIndex = parts.indexOf("cards")
            val attachmentIndex = parts.indexOf("attachments")
            val downloadIndex = parts.indexOf("download")
            require(cardIndex >= 0 && attachmentIndex > cardIndex && downloadIndex > attachmentIndex) { "无效的 Trello 附件地址" }
            val cardId = parts[cardIndex + 1]
            val attachmentId = parts[attachmentIndex + 1]
            val fileName = parts.drop(downloadIndex + 1).joinToString("/")
            require(fileName.isNotBlank()) { "Trello 附件缺少文件名" }
            val downloadUrl = "$API_ROOT/cards/${segment(cardId)}/attachments/${segment(attachmentId)}/download/${Uri.encode(fileName)}"
            (URL(downloadUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", "homework-buddy-android/0.1")
                setRequestProperty(
                    "Authorization",
                    "OAuth oauth_consumer_key=\"${oauthHeaderValue(BuildConfig.TRELLO_API_KEY)}\", oauth_token=\"${oauthHeaderValue(requireToken())}\"",
                )
            }.inputStream.use(BitmapFactory::decodeStream)
        }.getOrNull()
    }

    /** Downloads private Trello PDFs without exposing the device token to a viewer. */
    suspend fun downloadPdf(url: String, destination: java.io.File) = downloadAttachment(url, destination)

    /** Credentials stay on the Trello origin; signed storage redirects receive no token. */
    suspend fun downloadAttachment(url: String, destination: java.io.File) = withContext(Dispatchers.IO) {
        val source = Uri.parse(url)
        val parts = source.pathSegments
        val cardIndex = parts.indexOf("cards")
        val attachmentIndex = parts.indexOf("attachments")
        val downloadIndex = parts.indexOf("download")
        require(source.scheme == "https" && source.host in setOf("trello.com", "api.trello.com") &&
            cardIndex >= 0 && attachmentIndex == cardIndex + 2 && downloadIndex == attachmentIndex + 2 &&
            parts.size > downloadIndex + 1) { "请将文件直接上传为 Trello 附件" }
        val downloadUrl = "$API_ROOT/cards/${segment(parts[cardIndex + 1])}/attachments/${segment(parts[attachmentIndex + 1])}/download/${Uri.encode(parts.drop(downloadIndex + 1).joinToString("/"))}"
        var connection = URL(downloadUrl).openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            connection.setRequestProperty("Authorization", "OAuth oauth_consumer_key=\"${oauthHeaderValue(BuildConfig.TRELLO_API_KEY)}\", oauth_token=\"${oauthHeaderValue(requireToken())}\"")
            var redirects = 0
            while (connection.responseCode in listOf(301, 302, 303, 307, 308)) {
                check(redirects++ < 5) { "附件下载重定向过多" }
                val next = URL(connection.url, connection.getHeaderField("Location") ?: error("附件下载地址缺失"))
                require(next.protocol == "https") { "附件下载地址必须使用 HTTPS" }
                connection.disconnect()
                // Signed storage redirects must never receive Trello credentials.
                connection = (next.openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 15_000
                    readTimeout = 30_000
                }
            }
            if (connection.responseCode == 401) throw AuthorizationExpiredException("Trello 授权已过期，请家长重新授权")
            check(connection.responseCode in 200..299) { "附件下载失败（${connection.responseCode}）" }
            connection.inputStream.use { input ->
                destination.outputStream().use { output ->
                    val buffer = ByteArray(8192)
                    var total = 0L
                    while (true) {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        check(total <= 50L * 1024 * 1024) { "附件超过 50 MB，请压缩后重新上传" }
                        output.write(buffer, 0, count)
                    }
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    private suspend fun cards(listId: String, status: TaskStatus, dueOn: LocalDate? = null): List<HomeworkTask> {
        require(listId.isNotBlank()) { "请由家长选择作业看板" }
        val value = requestArray("GET", "/lists/${segment(listId)}/cards?fields=id,name,desc,start,due,labels,dateLastActivity&attachments=true&attachment_fields=url,name,mimeType")
        val now = ZonedDateTime.now(HOMEWORK_ZONE)
        return (0 until value.length()).mapNotNull { index ->
            val item = value.getJSONObject(index)
            val due = item.optString("due").takeIf { it.isNotBlank() && it != "null" }
                ?: if (dueOn == null && (status == TaskStatus.NEEDS_CORRECTION || status == TaskStatus.CORRECTED)) now.toOffsetDateTime().toString() else return@mapNotNull null
            val deadline = runCatching { OffsetDateTime.parse(due).atZoneSameInstant(HOMEWORK_ZONE) }.getOrNull() ?: return@mapNotNull null
            if (dueOn != null && deadline.toLocalDate() != dueOn) return@mapNotNull null
            val taskStatus = if (status == TaskStatus.TODO && !deadline.isAfter(now)) TaskStatus.OVERTIME else status
            val completedAt = if (status.isSubmitted) {
                completionTime(item.getString("id"), listId) ?: parseTrelloDate(item.optString("dateLastActivity"))
            } else null
            activityStore.restore(cardTask(item, taskStatus, deadline, completedAt))
        }
    }

    internal suspend fun tableTasks(bindingId: String): List<HomeworkTask> {
        demo?.let { return it.tasks().map(activityStore::restore) }
        val boardId = prefs.getString(BOARD, null) ?: request(
            "GET", "/lists/${segment(bindingId)}?fields=idBoard",
        ).getString("idBoard").also {
            if (tableBindingId == bindingId) prefs.edit().putString(BOARD, it).apply()
        }
        val board = "/boards/${segment(boardId)}"
        return coroutineScope {
            val lists = async { options("$board/lists?filter=open&fields=name").associate { it.id to it.name } }
            val cards = async {
                requestArray(
                    "GET", "$board/cards?filter=open&fields=name,desc,start,due,dueComplete,idList,closed,labels,dateLastActivity,dateCompleted" +
                        "&attachments=true&attachment_fields=url,name,mimeType",
                )
            }
            val actions = async {
                try {
                    requestArray("GET", "$board/actions?filter=commentCard&limit=1000&fields=type,data&memberCreator=false")
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    JSONArray()
                }
            }
            val listNames = lists.await()
            val boardCards = cards.await()
            val activity = parseHomeworkTableActivity(actions.await())
            val zone = ZoneId.systemDefault()
            val now = Instant.now()
            (0 until boardCards.length()).mapNotNull { index ->
                val item = boardCards.getJSONObject(index)
                val list = listNames[item.optString("idList")]?.ifEmpty { null } ?: "未知进度"
                val tableCard = item.toHomeworkTableCard(list) ?: return@mapNotNull null
                val deadline = Instant.ofEpochMilli(tableCard.dueAtMillis).atZone(zone)
                val status = tableCard.listStatus.let {
                    if (it == TaskStatus.TODO && !deadline.toInstant().isAfter(now)) TaskStatus.OVERTIME else it
                }
                val completedAt = tableCard.completedAtMillis?.let { Instant.ofEpochMilli(it).epochSecond }
                activityStore.restore(cardTask(item, status, deadline, completedAt, tableCard))
                    .withTableActivity(activity[item.getString("id")])
            }
        }
    }

    private fun cardTask(
        item: JSONObject,
        status: TaskStatus,
        deadline: ZonedDateTime,
        completedAt: Long?,
        tableCard: HomeworkTableCard? = null,
    ): HomeworkTask {
        val attachments = item.optJSONArray("attachments")?.let { array ->
            (0 until array.length()).mapNotNull { index ->
                val value = array.optJSONObject(index) ?: return@mapNotNull null
                val name = value.optString("name")
                if (name.startsWith("homework-review-")) return@mapNotNull null
                val url = value.optString("url").ifBlank { return@mapNotNull null }
                HomeworkAttachment(url, name, value.optString("mimeType"))
            }
        }.orEmpty()
        val description = homeworkDescriptionText(item.optString("desc"))
        val details = HomeworkTaskDetails.fromDescription(description)
        val subject = HomeworkTaskDetails.subject(description)
            ?: item.optJSONArray("labels")?.optJSONObject(0)?.optString("name")?.takeIf { it.isNotBlank() }
            ?: "作业"
        return HomeworkTask(
            item.getString("id"), subject, item.getString("name"), homeworkMinutes(description),
            deadline.toLocalTime(), status,
            photoUrls = attachments.filterNot { it.isAudio || it.isPdf }.map(HomeworkAttachment::url),
            attachments = attachments,
            dueDate = deadline.toLocalDate(), completedAtEpochSeconds = completedAt,
            updatedAtEpochSeconds = if (tableCard == null) parseTrelloDate(item.optString("dateLastActivity"))
                else tableCard.updatedAtMillis?.let { Instant.ofEpochMilli(it).epochSecond },
            type = details.type, task = details.task, link = details.link,
            description = HomeworkTaskDetails.displayText(description),
            requirements = HomeworkTaskDetails.requirements(description),
            isCorrection = status == TaskStatus.NEEDS_CORRECTION,
            gradeResult = HomeworkGradeResult.fromDescription(description),
            scheduledStartEpochSeconds = parseTrelloDate(item.optString("start")),
            scheduledDueEpochSeconds = parseTrelloDate(item.optString("due")),
            explicitEstimatedMinutes = explicitHomeworkMinutes(description),
            tableCard = tableCard,
            trelloLastActivityAtMillis = runCatching {
                OffsetDateTime.parse(item.optString("dateLastActivity")).toInstant().toEpochMilli()
            }.getOrNull(),
        )
    }

    private fun commentActions(cardId: String) = flow {
        var before: String? = null
        do {
            val cursor = before?.let { "&before=${segment(it)}" }.orEmpty()
            val actions = requestArray("GET", "/cards/${segment(cardId)}/actions?filter=commentCard&limit=1000$cursor")
            for (index in 0 until actions.length()) {
                emit(actions.getJSONObject(index))
            }
            before = if (actions.length() == 1000) actions.getJSONObject(actions.length() - 1).getString("id") else null
        } while (before != null)
    }

    private suspend fun postSubmissionComment(cardId: String, comment: String, retry: Boolean) {
        if (retry && commentActions(cardId).firstOrNull { it.optJSONObject("data")?.optString("text") == comment } != null) return
        request("POST", "/cards/${segment(cardId)}/actions/comments", mapOf("text" to comment))
    }

    /** Page through comments so newer unrelated activity cannot hide a review. */
    private suspend fun reviewComments(cardId: String): List<HomeworkReview> = commentActions(cardId)
        .mapNotNull { action ->
            HomeworkReview.parse(action.getString("id"), action.optString("date"), action.optJSONObject("data")?.optString("text").orEmpty())
        }
        .toList().distinctBy { it.id }.sortedByDescending { it.date }

    suspend fun reviews(cardId: String): HomeworkReviewContent {
        if (demo != null) return HomeworkReviewContent(emptyList(), emptyMap())
        val reviews = reviewComments(cardId)
        val attachmentIds = reviews.mapNotNullTo(mutableSetOf()) { it.attachmentId }
        if (attachmentIds.isEmpty()) return HomeworkReviewContent(reviews, emptyMap())
        val attachments = requestArray("GET", "/cards/${segment(cardId)}/attachments?fields=id,url,name,mimeType,isUpload")
        val media = mutableMapOf<String, HomeworkAttachment>()
        for (index in 0 until attachments.length()) {
            val value = attachments.getJSONObject(index)
            val id = value.getString("id")
            if (id in attachmentIds && value.optBoolean("isUpload")) {
                media[id] = HomeworkAttachment(value.optString("url"), value.optString("name"), value.optString("mimeType"))
            }
        }
        return HomeworkReviewContent(reviews, media)
    }

    /** Discover the third list for already-bound tablets without requiring reauthorization. */
    private suspend fun correctionListId(): String? {
        prefs.getString(CORRECTION_LIST, null)?.let { return it }
        val todo = prefs.getString(TODO_LIST, null) ?: return null
        val board = request("GET", "/lists/${segment(todo)}?fields=idBoard").getString("idBoard")
        return options("/boards/${segment(board)}/lists?fields=id,name&filter=open")
            .firstOrNull { it.name == CORRECTION_LIST_NAME }?.id?.also {
                prefs.edit().putString(CORRECTION_LIST, it).apply()
            }
    }

    /** Discover or create the fourth list for tablets already bound to a board. */
    private suspend fun correctedListId(): String = correctedListMutex.withLock {
        prefs.getString(CORRECTED_LIST, null)?.let { return@withLock it }
        val todo = prefs.getString(TODO_LIST, null) ?: error("请由家长选择作业看板")
        val board = request("GET", "/lists/${segment(todo)}?fields=idBoard").getString("idBoard")
        val list = options("/boards/${segment(board)}/lists?fields=id,name&filter=open")
            .firstOrNull { it.name == CORRECTED_LIST_NAME } ?: createList(board, CORRECTED_LIST_NAME)
        prefs.edit().putString(CORRECTED_LIST, list.id).apply()
        list.id
    }

    private suspend fun correctedTasks(dueOn: LocalDate? = null): List<HomeworkTask> = cards(correctedListId(), TaskStatus.CORRECTED, dueOn = dueOn)

    /** Revalidate the original card before reopening its submission controls. */
    suspend fun taskForCorrection(cardId: String): HomeworkTask = correctionTasks()
        .firstOrNull { it.id == cardId }
        ?: error("这份作业当前不是待改错状态，请刷新作业列表")

    private suspend fun correctionTasks(dueOn: LocalDate? = null): List<HomeworkTask> = correctionListId()
        ?.let { cards(it, TaskStatus.NEEDS_CORRECTION, dueOn = dueOn) }.orEmpty()

    private suspend fun createList(boardId: String, name: String): TrelloOption {
        val value = request("POST", "/boards/${segment(boardId)}/lists", mapOf("name" to name, "pos" to "bottom"))
        return TrelloOption(value.getString("id"), value.getString("name"))
    }

    private suspend fun attachmentNames(taskId: String): Set<String> {
        val value = requestArray("GET", "/cards/${segment(taskId)}/attachments?fields=name")
        return (0 until value.length()).map { value.getJSONObject(it).optString("name") }.toSet()
    }

    /** The move into 已完成 or 已改错 is the durable completion timestamp in Trello. */
    private suspend fun completionTime(cardId: String, doneListId: String): Long? {
        val actions = requestArray("GET", "/cards/${segment(cardId)}/actions?filter=updateCard:idList&limit=50&fields=date,data")
        return (0 until actions.length()).firstNotNullOfOrNull { index ->
            val action = actions.optJSONObject(index) ?: return@firstNotNullOfOrNull null
            val movedToDone = action.optJSONObject("data")?.optJSONObject("listAfter")?.optString("id") == doneListId
            if (!movedToDone) null else action.optString("date").takeIf { it.isNotBlank() }
                ?.let { runCatching { OffsetDateTime.parse(it).toEpochSecond() }.getOrNull() }
        }
    }

    private fun dateAt(epochSeconds: Long) = java.time.Instant.ofEpochSecond(epochSeconds).atZone(HOMEWORK_ZONE).toLocalDate()

    private fun attachmentMetadata(uri: Uri, submissionId: String, index: Int, photoNamePrefix: String?): Pair<String, String> {
        val suppliedMimeType = context.contentResolver.getType(uri)
        val pathExtension = uri.lastPathSegment?.substringAfterLast('.', "")?.lowercase().orEmpty()
        val audioExtension = pathExtension.takeIf { it in AUDIO_EXTENSIONS }
        val isAudio = suppliedMimeType?.startsWith("audio/", true) == true || audioExtension != null
        val mimeType = suppliedMimeType?.takeIf { it != "application/octet-stream" }
            ?: audioExtension?.let(::audioMimeType)
            ?: if (isAudio) "audio/mp4" else "image/jpeg"
        val extension = if (isAudio) audioExtension ?: MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType) ?: "m4a"
            else MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType) ?: "jpg"
        val number = index + 1
        val name = when {
            isAudio -> "homework-audio-$submissionId-$number.$extension"
            photoNamePrefix != null && mimeType.startsWith("image/") -> "${photoNamePrefix}_第${number}张_$submissionId.$extension"
            else -> "homework-$submissionId-$number.$extension"
        }
        return name to mimeType
    }

    private fun audioMimeType(extension: String): String = when (extension) {
        "mp3" -> "audio/mpeg"
        "wav" -> "audio/wav"
        "3gp", "3gpp" -> "audio/3gpp"
        "amr" -> "audio/amr"
        "aac" -> "audio/aac"
        "ogg", "opus" -> "audio/ogg"
        else -> "audio/mp4"
    }

    private fun attachFile(taskId: String, attachment: Uri, name: String, mimeType: String) {
        val boundary = "Trello-${UUID.randomUUID()}"
        val connection = connection("POST", "/cards/${segment(taskId)}/attachments", emptyMap()).apply {
            doOutput = true
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        }
        DataOutputStream(connection.outputStream).use { out ->
            fun field(name: String, value: String) {
                out.write("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n".toByteArray(StandardCharsets.UTF_8))
            }
            field("name", name)
            out.write("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"$name\"\r\nContent-Type: $mimeType\r\n\r\n".toByteArray(StandardCharsets.UTF_8))
            context.contentResolver.openInputStream(attachment)?.use { it.copyTo(out) } ?: error("无法读取作业附件")
            out.writeBytes("\r\n--$boundary--\r\n")
        }
        read(connection)
    }

    private suspend fun options(path: String): List<TrelloOption> {
        val value = requestArray("GET", path)
        return (0 until value.length()).map { value.getJSONObject(it).let { item -> TrelloOption(item.getString("id"), item.getString("name")) } }
    }

    private suspend fun request(
        method: String,
        path: String,
        values: Map<String, String> = emptyMap(),
        body: JSONObject? = null,
    ): JSONObject = withContext(Dispatchers.IO) {
        val connection = connection(method, path, values)
        try {
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            JSONObject(read(connection))
        } finally {
            connection.disconnect()
        }
    }

    private suspend fun requestArray(method: String, path: String): JSONArray = withContext(Dispatchers.IO) {
        JSONArray(read(connection(method, path, emptyMap())))
    }

    private fun connection(method: String, path: String, values: Map<String, String>): HttpURLConnection {
        val query = linkedMapOf("key" to BuildConfig.TRELLO_API_KEY, "token" to requireToken()).apply { putAll(values) }
            .entries.joinToString("&") { "${encode(it.key)}=${encode(it.value)}" }
        val separator = if (path.contains("?")) "&" else "?"
        return (URL("$API_ROOT$path$separator$query").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15_000
            readTimeout = 30_000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "homework-buddy-android/0.1")
        }
    }

    private fun read(connection: HttpURLConnection): String {
        val status = connection.responseCode
        val stream = if (status in 200..299) connection.inputStream else connection.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        // An expired or revoked token answers every request with 401. Surface it
        // as a dedicated type so the UI can restart the authorization flow
        // instead of showing a generic sync error the parent never acts on.
        if (status == 401) throw AuthorizationExpiredException("Trello 授权已过期，请家长重新授权")
        if (status !in 200..299) {
            val message = runCatching { JSONObject(text).optString("message") }.getOrDefault("")
            throw TrelloHttpException(status, message.ifBlank { "Trello 请求失败（$status）" })
        }
        return text
    }

    private fun requireToken() = token ?: error("请由家长重新授权 Trello")
    private fun requiredDoneList() = prefs.getString(DONE_LIST, null) ?: error("请由家长选择作业看板")
    private fun encode(value: String) = URLEncoder.encode(value, StandardCharsets.UTF_8.name())
    private fun segment(value: String) = Uri.encode(value)
    private fun oauthHeaderValue(value: String) = value.replace("\\", "\\\\").replace("\"", "\\\"")

    companion object {
        private const val API_ROOT = "https://api.trello.com/1"
        // This HTTPS origin is already registered with the existing Trello
        // Power-Up. Android verifies ownership through assetlinks.json before
        // delivering the fragment to this signed application.
        private const val CALLBACK_URL = "https://www.cyeam.com/homework/trello/android/callback"
        private const val PREFS = "trello_connection"
        private const val TOKEN = "token"
        private const val VERIFY_BINDING = "verify_binding"
        private const val BOARD = "board_id"
        private const val TODO_LIST = "todo_list_id"
        private const val DONE_LIST = "done_list_id"
        private const val CORRECTED_LIST = "corrected_list_id"
        private const val CORRECTED_LIST_NAME = "已改错"
        private const val CORRECTION_LIST = "correction_list_id"
        private const val CORRECTION_LIST_NAME = "待改错"
        private const val TODO_LIST_NAME = "待完成"
        private const val DONE_LIST_NAME = "已完成"
        private val AUDIO_EXTENSIONS = setOf("m4a", "mp4", "mp3", "wav", "3gp", "3gpp", "amr", "aac", "ogg", "opus")
        private val HOMEWORK_ZONE: ZoneId = ZoneId.of("Asia/Shanghai")

        /** Called by MainActivity for the app-link redirect after Trello consent. */
        fun saveAuthorizationResult(context: Context, uri: Uri?): Boolean {
            if (uri?.scheme != "https" || uri.host != "www.cyeam.com" || uri.path != "/homework/trello/android/callback") return false
            val fragment = uri.fragment ?: return false
            val token = Uri.parse("https://callback/?$fragment").getQueryParameter("token")?.takeIf { it.isNotBlank() } ?: return false
            if (BuildConfig.PLAY_DISTRIBUTION) return false
            storeAuthorization(context, token)
            return true
        }

        private fun storeAuthorization(context: Context, token: String) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(TOKEN, DeviceTokenCipher.encrypt(token))
                .putBoolean(VERIFY_BINDING, true).apply()
        }
    }
}

internal fun explicitHomeworkMinutes(desc: String): Int? = desc.lineSequence().mapNotNull { line ->
    Regex("^[\\t ]*预计用时[\\t ]*[:：][\\t ]*(\\d+)[\\t ]*(?:分钟)?[\\t ]*$")
        .find(line)?.groupValues?.getOrNull(1)?.toIntOrNull()
}.firstOrNull { it in 1..180 }

private fun homeworkMinutes(desc: String): Int = explicitHomeworkMinutes(desc) ?: desc.lineSequence().mapNotNull { line ->
    Regex("^\\s*预计用时:\\s*(\\d+)").find(line)?.groupValues?.getOrNull(1)?.toIntOrNull()
}.firstOrNull { it in 1..180 } ?: 20

internal fun parseTrelloDate(value: String?): Long? =
    value?.takeIf { it.isNotBlank() && it != "null" }
        ?.let { runCatching { OffsetDateTime.parse(it).toEpochSecond() }.getOrNull() }

/** Optional older list IDs may be absent; all saved IDs must match the accessible board. */
internal fun savedBindingMatches(saved: Map<String, String?>, lists: List<TrelloOption>): Boolean =
    saved.all { (name, id) -> id == null || lists.any { it.id == id && it.name == name } }
