package com.homeworkbuddy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

class AppLocaleManagerTest {
    @Test
    fun mapsSupportedLanguageTags() {
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromTag(null))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromTag(""))
        assertEquals(AppLanguage.EN, AppLanguage.fromTag("en"))
        assertEquals(AppLanguage.EN, AppLanguage.fromTag("en-US"))
        assertEquals(AppLanguage.ZH_CN, AppLanguage.fromTag("zh"))
        assertEquals(AppLanguage.ZH_CN, AppLanguage.fromTag("zh-CN"))
        assertEquals(AppLanguage.ZH_CN, AppLanguage.fromTag("zh-SG"))
        assertEquals(AppLanguage.ZH_TW, AppLanguage.fromTag("zh-TW"))
        assertEquals(AppLanguage.ZH_TW, AppLanguage.fromTag("zh-HK"))
        assertEquals(AppLanguage.ZH_TW, AppLanguage.fromTag("zh-MO"))
        assertEquals(AppLanguage.ZH_TW, AppLanguage.fromTag("zh-Hant-TW"))
        assertEquals(AppLanguage.JA, AppLanguage.fromTag("ja"))
        assertEquals(AppLanguage.JA, AppLanguage.fromTag("ja-JP"))
        assertEquals(AppLanguage.KO, AppLanguage.fromTag("ko"))
        assertEquals(AppLanguage.KO, AppLanguage.fromTag("ko-KR"))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromTag("fr-FR"))
    }

    @Test
    fun resolvesExpectedLocales() {
        assertNull(AppLanguage.SYSTEM.toLocale())
        assertEquals(Locale.ENGLISH, AppLanguage.EN.toLocale())
        assertEquals(Locale.SIMPLIFIED_CHINESE, AppLanguage.ZH_CN.toLocale())
        assertEquals("Hant", AppLanguage.ZH_TW.toLocale()?.script)
        assertEquals(Locale.JAPANESE, AppLanguage.JA.toLocale())
        assertEquals(Locale.KOREAN, AppLanguage.KO.toLocale())
    }
}
