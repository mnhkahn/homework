package com.homeworkbuddy

import android.net.Uri
import org.json.JSONObject
import java.net.URI

/** Normalized type-specific content extracted from one Trello card description. */
data class HomeworkTaskDetails(
    val type: HomeworkTaskType,
    val task: String? = null,
    val link: String? = null,
) {
    companion object {
        private const val TRANSLATE_HOST = "www.cyeam.com"
        private const val TRANSLATE_PATH = "/ai/translate"
        private val typeLine = Regex("(?im)^\\s*(?:type|类型|作业类型)\\s*[:：]\\s*(normal|word_memorization|english_reading|pdf_attachment|arithmetic|preview|口算|普通作业|背单词|阅读英语|附件PDF|预习)\\s*$")
        private val taskLine = Regex("(?im)^\\s*(?:task|作业内容)\\s*[:：]\\s*(.+?)\\s*$")
        private val previewRequirementsLine = Regex("(?im)^[\\t ]*(?:预习要求|preview_requirements)[\\t ]*[:：][\\t ]*")
        private val wordLine = Regex("(?im)^\\s*背单词\\s*[:：]\\s*(.+?)\\s*$")
        private val readingWordLine = Regex("""(?im)^[ \t]*读单词[ \t]*[:：][ \t]*(.+)$""")
        private val readingLinkLine = Regex("""(?im)^[ \t]*阅读英语链接[ \t]*[:：][ \t]*(\S+)[ \t]*$""")
        private val translationLinkLine = Regex("(?im)^[\\t ]*翻译链接[\\t ]*[:：][\\t ]*(\\S+)[\\t ]*$")
        private val homeworkLinkLine = Regex("(?im)^[\\t ]*(?:link|链接|作业链接)[\\t ]*[:：][\\t ]*(\\S+)[\\t ]*$")
        private val durationLine = Regex("(?im)^\\s*预计用时\\s*[:：].*$")
        private val subjectLine = Regex("(?im)^[\\t ]*(?:学科|subject)[\\t ]*[:：][\\t ]*(.*?)[\\t ]*$")
        private val requirementsBlock = Regex(
            """(?im)^[ \t]*作业要求[ \t]*[:：][ \t]*(.*(?:\r?\n(?![ \t]*(?:$|(?:学科|作业类型|类型|作业内容|背单词|读单词|(?:作业|翻译|阅读英语|背单词)?链接|预计用时|打分结果|预习要求|subject|type|task|link|preview_requirements)[ \t]*[:：])).*)*)""",
        )
        private val vocabulary = Regex("^[A-Za-z]+(?:['’-][A-Za-z]+)*(?: +[A-Za-z]+(?:['’-][A-Za-z]+)*)*$")
        private val vocabularyAnnotation = Regex("\\(([^()]*)\\)|（([^（）]*)）")

        /**
         * Explicit type always wins. For Trello descriptions we accept either
         * the JSON payload used by the parent app or readable `类型:` lines.
         */
        fun fromDescription(description: String): HomeworkTaskDetails {
            val json = description.trim().takeIf(String::isNotBlank)?.let { value -> runCatching { JSONObject(value) }.getOrNull() }
            val metadata = description.substringBefore("英语原文：").substringBefore("英语原文:")
            val contentDescription = if (json == null) withoutRequirements(metadata) else description
            val explicit = json?.optString("type")?.toTaskType()
                ?: typeLine.find(contentDescription)?.groupValues?.getOrNull(1)?.toTaskType()
            if (explicit == HomeworkTaskType.ARITHMETIC) {
                // Arithmetic is multiline; the legacy taskLine only captures one line.
                val content = if (json != null) json.optString("task") else {
                    val body = contentDescription.withoutMetadata()
                    val marker = Regex("(?im)^[\\t ]*(?:task|作业内容)[\\t ]*[:：][\\t ]*").find(body)
                    (if (marker != null) body.substring(marker.range.last + 1) else body).trim()
                }
                return HomeworkTaskDetails(HomeworkTaskType.ARITHMETIC, content)
            }
            val rawTask = if (json != null) {
                json.optString("task").ifBlank { null }
            } else {
                wordLine.find(contentDescription)?.groupValues?.getOrNull(1)?.trim()
                    ?: taskLine.find(contentDescription)?.groupValues?.getOrNull(1)?.trim()
                    ?: contentDescription.withoutMetadata().ifBlank { null }
            }
            val suppliedLink = json?.optString("link")?.ifBlank { null }
                ?: homeworkLinkLine.find(contentDescription)?.groupValues?.getOrNull(1)?.trim()
                ?: translationLinkLine.find(contentDescription)?.groupValues?.getOrNull(1)?.trim()

            return when (explicit) {
                HomeworkTaskType.WORD_MEMORIZATION -> HomeworkTaskDetails(
                    HomeworkTaskType.WORD_MEMORIZATION,
                    words(rawTask) ?: rawTask,
                    vocabularyLink(suppliedLink) ?: vocabularyLink(rawTask),
                )
                HomeworkTaskType.ENGLISH_READING -> {
                    val readingLink = readingLink(readingLinkLine.find(contentDescription)?.groupValues?.get(1))
                        ?: readingLink(suppliedLink)
                        ?: readingLink(rawTask)
                    val readAloudWords = words(json?.optString("words") ?: readingWordLine.find(contentDescription)?.groupValues?.get(1))
                    HomeworkTaskDetails(HomeworkTaskType.ENGLISH_READING, readAloudWords ?: readingLink ?: rawTask, readingLink)
                }
                HomeworkTaskType.ARITHMETIC -> HomeworkTaskDetails(HomeworkTaskType.ARITHMETIC, rawTask)
                HomeworkTaskType.PREVIEW -> {
                    val requirements = if (json != null) json.optString("preview_requirements").trim() else
                        previewRequirementsLine.find(contentDescription)?.let { contentDescription.substring(it.range.last + 1).trim() }.orEmpty()
                    HomeworkTaskDetails(HomeworkTaskType.PREVIEW, requirements.ifBlank { null })
                }
                HomeworkTaskType.NORMAL -> HomeworkTaskDetails(HomeworkTaskType.NORMAL, rawTask, homeworkLink(suppliedLink, rawTask))
                null -> infer(rawTask).let { inferred ->
                    when (inferred.type) {
                        HomeworkTaskType.NORMAL -> inferred.copy(link = homeworkLink(suppliedLink, rawTask))
                        HomeworkTaskType.WORD_MEMORIZATION -> inferred.copy(link = vocabularyLink(suppliedLink) ?: inferred.link)
                        else -> inferred
                    }
                }
            }
        }

        internal fun readingText(description: String?): String? {
            if (description.isNullOrBlank()) return null
            val json = runCatching { JSONObject(description.trim()) }.getOrNull()
            val text = if (json != null) json.optString("reading_text") else {
                val marker = Regex("(?m)^[ \t]*英语原文[:：][ \t]*").find(description) ?: return null
                description.substring(marker.range.last + 1).substringBefore("英语译文：").substringBefore("英语译文:")
            }
            return text.trim().ifBlank { null }
        }

        internal fun subject(description: String): String? {
            val trimmed = description.trim()
            if (trimmed.isEmpty()) return null
            val json = runCatching { JSONObject(trimmed) }.getOrNull()
            if (json != null) return normalizeSubject(json.opt("subject") as? String)
            val metadata = description.substringBefore("英语原文：").substringBefore("英语原文:")
            return subjectLine.findAll(metadata)
                .mapNotNull { normalizeSubject(it.groupValues[1]) }
                .firstOrNull()
        }

        internal fun normalizeSubject(value: String?): String? {
            val trimmed = value?.trim()?.takeIf(String::isNotEmpty) ?: return null
            return canonicalSubjects[trimmed.lowercase()] ?: trimmed
        }

        internal fun isCanonicalSubject(value: String?): Boolean {
            val trimmed = value?.trim()?.takeIf(String::isNotEmpty) ?: return false
            return trimmed.lowercase() in canonicalSubjects
        }

        private val canonicalSubjects = mapOf(
            "chinese" to "语文", "语文" to "语文",
            "math" to "数学", "mathematics" to "数学", "数学" to "数学",
            "english" to "英语", "英语" to "英语",
            "physics" to "物理", "物理" to "物理",
            "chemistry" to "化学", "化学" to "化学",
            "biology" to "生物", "生物" to "生物",
            "history" to "历史", "历史" to "历史",
            "geography" to "地理", "地理" to "地理",
            "politics" to "政治", "政治" to "政治", "道法" to "政治", "道德与法治" to "政治", "思想政治" to "政治",
            "science" to "科学", "科学" to "科学",
            "pe" to "体育", "sports" to "体育", "体育" to "体育", "体育与健康" to "体育",
            "music" to "音乐", "音乐" to "音乐",
            "art" to "美术", "美术" to "美术",
            "it" to "信息技术", "info_tech" to "信息技术", "info-tech" to "信息技术",
            "information_technology" to "信息技术", "information-technology" to "信息技术",
            "信息技术" to "信息技术", "信息科技" to "信息技术",
            "general_tech" to "通用技术", "general-tech" to "通用技术", "通用技术" to "通用技术",
            "summary" to "总结", "总结" to "总结",
            "other" to "其他", "其他" to "其他", "其它" to "其他",
        )

        internal fun requirements(description: String): String? {
            val json = runCatching { JSONObject(description.trim()) }.getOrNull()
            val value = if (json != null) json.opt("requirements") as? String
            else requirementsBlock.find(description.substringBefore("英语原文：").substringBefore("英语原文:"))?.groupValues?.get(1)
            return value?.trim()?.ifBlank { null }
        }

        internal fun withoutRequirements(description: String): String =
            requirementsBlock.replace(description, "").trim()

        /** Keep every detail line; structured JSON is rendered as readable content. */
        fun displayText(description: String): String? {
            val json = runCatching { JSONObject(description.trim()) }.getOrNull()
            return (if (json == null) description else listOf(
                json.optString("task"), json.optString("link"),
                json.optString("reading_text").takeIf(String::isNotBlank)?.let { "英语原文：\n$it" }.orEmpty(),
                json.optString("preview_requirements").takeIf(String::isNotBlank)?.let { "预习要求：\n$it" }.orEmpty(),
            ).filter(String::isNotBlank).distinct().joinToString("\n")).trim().ifBlank { null }
        }

        internal fun withPreviewRequirements(description: String, requirements: String): String {
            val details = fromDescription(description)
            check(details.type == HomeworkTaskType.PREVIEW) { "Trello 卡片已改为其他作业类型" }
            val value = requirements.trim()
            if (details.task.orEmpty() == value) return description

            val json = runCatching { JSONObject(description.trim()) }.getOrNull()
            if (json != null) return json.put("preview_requirements", value).toString()

            val field = previewRequirementsLine.find(description)
            val prefix = if (field == null) "${description.trimEnd()}\n\n"
                else description.substring(0, field.range.first)
            val followingRequirement = field?.let { requirementsBlock.find(description, it.range.last + 1) }
            val suffix = followingRequirement?.let { "\n\n${it.value}" }.orEmpty()
            return "${prefix}预习要求：\n$value$suffix"
        }

        private fun homeworkLink(suppliedLink: String?, rawTask: String?): String? =
            (suppliedLink ?: rawTask?.trim())?.takeIf(HomeworkLinks::isWebUrl)

        private fun infer(rawTask: String?): HomeworkTaskDetails {
            val value = rawTask?.trim().orEmpty()
            if (isEnglishReadingLink(value)) return HomeworkTaskDetails(HomeworkTaskType.ENGLISH_READING, value, value)
            if (isVocabularyPage(value)) return HomeworkTaskDetails(HomeworkTaskType.WORD_MEMORIZATION, link = value)
            val normalizedWords = words(value)
            return if (normalizedWords != null) HomeworkTaskDetails(HomeworkTaskType.WORD_MEMORIZATION, normalizedWords)
            else HomeworkTaskDetails(HomeworkTaskType.NORMAL, rawTask, homeworkLink(null, rawTask))
        }

        private fun String.withoutMetadata(): String = durationLine.replace(this, "")
            .let { subjectLine.replace(it, "") }
            .let { typeLine.replace(it, "") }
            .let { wordLine.replace(it, "") }
            .let { translationLinkLine.replace(it, "") }
            .let { homeworkLinkLine.replace(it, "") }
            .trim()

        private fun words(value: String?): String? {
            // Cards may include English continuations and Chinese glosses, e.g.
            // post(office), cell(phone)(手机). Keep English continuations in one phrase.
            val expanded = value?.let { text ->
                vocabularyAnnotation.replace(text) { match ->
                    val annotation = match.groupValues.drop(1).firstOrNull(String::isNotEmpty).orEmpty().trim()
                    when {
                        vocabulary.matches(annotation) -> " $annotation "
                        annotation.matches(Regex("[\\p{IsHan}\\s、，。；：]+")) -> ""
                        else -> match.value
                    }
                }
            }
            val entries = expanded.orEmpty().split(',', '，')
                .map { it.trim().replace(Regex("\\s+"), " ") }
                .filter(String::isNotEmpty)
            return entries.takeIf { it.isNotEmpty() && it.all(vocabulary::matches) }?.joinToString(",")
        }

        internal fun vocabularyWords(task: HomeworkTask): List<String> {
            val hasLink = vocabularyLink(task.link) != null
            val usesNativeWords = when (task.type) {
                // An explicit word list takes precedence over any supplemental link.
                HomeworkTaskType.WORD_MEMORIZATION -> true
                HomeworkTaskType.ENGLISH_READING -> hasLink || readingText(task.description) != null
                else -> false
            }
            if (!usesNativeWords) return emptyList()
            val assignedWords = words(task.task) ?: if (task.type == HomeworkTaskType.WORD_MEMORIZATION) {
                task.description?.let(::fromDescription)?.takeIf { it.type == task.type }?.task?.let(::words)
            } else null
            return assignedWords?.split(',')?.map { it.lowercase() }?.distinct().orEmpty()
        }

        private fun readingLink(value: String?): String? {
            val text = value?.trim() ?: return null
            return vocabularyLink(if (text.startsWith("$TRANSLATE_PATH?")) "https://$TRANSLATE_HOST$text" else text)
        }

        // Older tablet versions cached a generated URL even when the card contained only words.
        internal fun restoreVocabularyLink(task: HomeworkTask): String? {
            val stored = vocabularyLink(task.link) ?: vocabularyLink(task.task)
            val description = task.description ?: return stored
            if (stored == null) return fromDescription(description).link
            if (!isVocabularyPage(stored) || words(task.task) == null) return stored
            return fromDescription(description).link ?: description.lineSequence()
                .map(String::trim)
                .firstOrNull(HomeworkLinks::isWebUrl)
        }

        private fun vocabularyLink(value: String?): String? {
            val text = value?.trim() ?: return null
            val url = if (text.startsWith('[') && text.endsWith(')')) text.substringAfter("](", "").dropLast(1) else text
            return url.takeIf(HomeworkLinks::isWebUrl)
        }

        private fun isVocabularyPage(value: String): Boolean {
            if (!HomeworkLinks.isWebUrl(value)) return false
            val uri = URI(value)
            return uri.host.equals(TRANSLATE_HOST, true) && uri.path == TRANSLATE_PATH &&
                uri.rawQuery.orEmpty().split('&').any { it.startsWith("word=") || it.startsWith("words=") }
        }

        private fun isEnglishReadingLink(value: String): Boolean = runCatching {
            val uri = Uri.parse(value)
            uri.scheme == "https" && uri.host == TRANSLATE_HOST && uri.path == TRANSLATE_PATH &&
                uri.getQueryParameter("textbook")?.toIntOrNull() != null &&
                uri.getQueryParameter("article")?.toIntOrNull() != null
        }.getOrDefault(false)

        private fun String.toTaskType(): HomeworkTaskType? = when (lowercase()) {
            "arithmetic", "口算" -> HomeworkTaskType.ARITHMETIC
            "preview", "预习" -> HomeworkTaskType.PREVIEW
            "normal" -> HomeworkTaskType.NORMAL
            "普通作业" -> HomeworkTaskType.NORMAL
            "word_memorization" -> HomeworkTaskType.WORD_MEMORIZATION
            "背单词" -> HomeworkTaskType.WORD_MEMORIZATION
            // Legacy PDF cards are ordinary homework with attachments.
            "pdf_attachment", "附件pdf" -> HomeworkTaskType.NORMAL
            "english_reading" -> HomeworkTaskType.ENGLISH_READING
            "阅读英语" -> HomeworkTaskType.ENGLISH_READING
            else -> null
        }
    }
}
