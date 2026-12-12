package com.homeworkbuddy

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URI
import java.util.Locale
import java.util.concurrent.TimeUnit

data class StudyToolEntry(
    val id: String,
    val title: String,
    val titles: Map<String, String> = emptyMap(),
    val url: String,
    val icon: String = "",
    val printable: Boolean = false,
) {
    fun displayTitle(locale: Locale = Locale.getDefault()): String {
        val lang = locale.language.lowercase(Locale.ROOT)
        val script = locale.script
        val country = locale.country.uppercase(Locale.ROOT)
        val candidates = buildList {
            if (lang == "zh" && (script.equals("Hant", true) || country in setOf("TW", "HK", "MO"))) {
                add("zh-Hant")
            }
            if (lang.isNotBlank()) add(lang)
        }
        for (key in candidates) {
            titles[key]?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return title
    }
}

/**
 * Fetches and caches the ordered built-in study tools catalog from
 * homework-gateway (`GET /api/tools`), falling back to bundled defaults when
 * offline or before the first sync.
 */
object StudyToolsCatalog {
    private const val TAG = "StudyToolsCatalog"
    private const val PREFS = "study_tools_catalog_v1"
    private const val KEY_JSON = "catalog_json"
    const val DEFAULT_CATALOG_URL = "https://homework.cyeam.com/api/tools"

    private val httpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    fun defaultTools(context: Context): List<StudyToolEntry> = listOf(
        StudyToolEntry(
            id = "cyeam-24",
            title = context.getString(R.string.tool_game_24),
            url = GameActivity.GAME_24_URL,
            icon = "game_24",
            printable = false,
        ),
        StudyToolEntry(
            id = "cyeam-sudoku",
            title = context.getString(R.string.tool_sudoku),
            url = GameActivity.SUDOKU_URL,
            icon = "sudoku",
            printable = false,
        ),
        StudyToolEntry(
            id = "cyeam-arithmetic",
            title = context.getString(R.string.tool_arithmetic),
            url = GameActivity.ARITHMETIC_URL,
            icon = "calculate",
            printable = true,
        ),
        StudyToolEntry(
            id = "cyeam-pinyin",
            title = context.getString(R.string.tool_pinyin),
            url = GameActivity.PINYIN_URL,
            icon = "pinyin",
            printable = true,
        ),
        StudyToolEntry(
            id = "cyeam-dictionary",
            title = context.getString(R.string.tool_dictionary),
            url = GameActivity.DICTIONARY_URL,
            icon = "dictionary",
            printable = true,
        ),
        StudyToolEntry(
            id = "cyeam-templates",
            title = context.getString(R.string.tool_templates),
            url = GameActivity.TEMPLATES_URL,
            icon = "templates",
            printable = true,
        ),
        StudyToolEntry(
            id = "cyeam-english-reading",
            title = context.getString(R.string.tool_english_reading),
            url = GameActivity.ENGLISH_READING_URL,
            icon = "reading",
            printable = false,
        ),
    )

    fun cachedOrDefault(context: Context): List<StudyToolEntry> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_JSON, null)
        return raw?.let(::parseCatalog) ?: defaultTools(context)
    }

    suspend fun refresh(context: Context): List<StudyToolEntry>? = withContext(Dispatchers.IO) {
        val endpoint = catalogUrlFor(TeacherDeviceStore.config(context)?.websocketUrl)
        runCatching {
            val request = Request.Builder()
                .url(endpoint)
                .header("Accept", "application/json")
                .build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val body = response.body?.string() ?: return@use null
                val parsed = parseCatalog(body) ?: return@use null
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_JSON, body)
                    .apply()
                parsed
            }
        }.onFailure { error ->
            Log.w(TAG, "Unable to refresh study tools catalog from $endpoint", error)
        }.getOrNull()
    }

    internal fun catalogUrlFor(connectionUrl: String?): String {
        val raw = connectionUrl?.trim()?.takeIf { it.isNotBlank() } ?: return DEFAULT_CATALOG_URL
        val uri = runCatching { URI(raw) }.getOrNull() ?: return DEFAULT_CATALOG_URL
        val host = uri.host?.lowercase(Locale.ROOT) ?: return DEFAULT_CATALOG_URL
        if (host != "cyeam.com" && !host.endsWith(".cyeam.com")) return DEFAULT_CATALOG_URL
        val port = if (uri.port > 0 && uri.port != 443) ":${uri.port}" else ""
        return "https://$host$port/api/tools"
    }

    internal fun isAllowedToolUrl(rawUrl: String): Boolean {
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        return uri.scheme.equals("https", ignoreCase = true) &&
            (host == "cyeam.com" || host.endsWith(".cyeam.com"))
    }

    internal fun parseCatalog(jsonText: String): List<StudyToolEntry>? {
        val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return null
        val array = root.optJSONArray("tools") ?: return null
        val seenIds = HashSet<String>()
        val result = ArrayList<StudyToolEntry>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val id = item.optString("id").trim()
            val title = item.optString("title").trim()
            val url = item.optString("url").trim()
            if (id.isEmpty() || title.isEmpty() || !isAllowedToolUrl(url) || !seenIds.add(id)) continue
            val titlesObj = item.optJSONObject("titles")
            val titles = buildMap {
                if (titlesObj != null) {
                    val keys = titlesObj.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        val value = titlesObj.optString(key).trim()
                        if (value.isNotEmpty()) put(key, value)
                    }
                }
            }
            val icon = item.optString("icon").trim()
            val printable = item.optBoolean("printable", false)
            result += StudyToolEntry(
                id = id,
                title = title,
                titles = titles,
                url = url,
                icon = icon,
                printable = printable,
            )
        }
        return result.takeIf { it.isNotEmpty() }
    }
}
