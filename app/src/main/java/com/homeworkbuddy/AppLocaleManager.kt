package com.homeworkbuddy

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import java.util.Locale

enum class AppLanguage(val tag: String, val nativeLabel: String) {
    SYSTEM("", ""),
    ZH_CN("zh-CN", "简体中文"),
    ZH_TW("zh-Hant-TW", "繁體中文"),
    EN("en", "English"),
    JA("ja", "日本語"),
    KO("ko", "한국어");

    fun toLocale(): Locale? = when (this) {
        SYSTEM -> null
        ZH_CN -> Locale.SIMPLIFIED_CHINESE
        ZH_TW -> Locale.forLanguageTag("zh-Hant-TW")
        EN -> Locale.ENGLISH
        JA -> Locale.JAPANESE
        KO -> Locale.KOREAN
    }

    companion object {
        fun fromTag(tag: String?): AppLanguage {
            val normalized = tag?.trim().orEmpty()
            if (normalized.isEmpty()) return SYSTEM
            return when {
                normalized.equals("zh-TW", ignoreCase = true) ||
                    normalized.equals("zh-HK", ignoreCase = true) ||
                    normalized.equals("zh-MO", ignoreCase = true) ||
                    normalized.contains("Hant", ignoreCase = true) -> ZH_TW
                normalized.startsWith("zh", ignoreCase = true) -> ZH_CN
                normalized.startsWith("ja", ignoreCase = true) -> JA
                normalized.startsWith("ko", ignoreCase = true) -> KO
                normalized.startsWith("en", ignoreCase = true) -> EN
                else -> SYSTEM
            }
        }
    }
}

object AppLocaleManager {
    private const val PREFS_NAME = "app_locale_prefs"
    private const val KEY_LANGUAGE_TAG = "language_tag"

    fun getLanguage(context: Context): AppLanguage {
        val saved = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_LANGUAGE_TAG, "")
            .orEmpty()
        if (saved.isNotEmpty()) return AppLanguage.fromTag(saved)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val appLocales = runCatching {
                context.getSystemService(LocaleManager::class.java)?.applicationLocales
            }.getOrNull()
            if (appLocales != null && !appLocales.isEmpty) {
                return AppLanguage.fromTag(appLocales[0]?.toLanguageTag())
            }
        }
        return AppLanguage.SYSTEM
    }

    fun getEffectiveLocale(context: Context): Locale {
        val selected = getLanguage(context).toLocale()
        if (selected != null) return selected
        return context.resources.configuration.locales.get(0) ?: Locale.getDefault()
    }

    fun isChineseLocale(context: Context): Boolean =
        getEffectiveLocale(context).language.equals("zh", ignoreCase = true)

    fun setLanguage(context: Context, language: AppLanguage) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LANGUAGE_TAG, language.tag)
            .commit()

        val targetLocale = language.toLocale()
            ?: Resources.getSystem().configuration.locales.get(0)
            ?: Locale.getDefault()
        Locale.setDefault(targetLocale)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching {
                val manager = context.getSystemService(LocaleManager::class.java)
                manager?.applicationLocales = if (language == AppLanguage.SYSTEM) {
                    LocaleList.getEmptyLocaleList()
                } else {
                    LocaleList.forLanguageTags(language.tag)
                }
            }
        }
    }

    fun wrapContext(base: Context): Context {
        val language = getLanguage(base)
        val locale = language.toLocale()
        if (locale == null) {
            val sysLocale = Resources.getSystem().configuration.locales.get(0)
            if (sysLocale != null) Locale.setDefault(sysLocale)
            return base
        }
        Locale.setDefault(locale)
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        config.setLocales(LocaleList(locale))
        return base.createConfigurationContext(config)
    }
}
