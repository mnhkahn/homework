package com.homeworkbuddy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class StudyToolsCatalogTest {
    @Test fun parsesOrderedCatalogAndFiltersDisallowedUrls() {
        val json = """
            {
              "version": 1,
              "tools": [
                {
                  "id": "cyeam-arithmetic",
                  "title": "口算大通关",
                  "titles": {"zh": "口算大通关", "zh-Hant": "口算大通關", "en": "Mental Math"},
                  "url": "https://homework.cyeam.com/tools/arithmetic",
                  "icon": "calculate",
                  "printable": true
                },
                {
                  "id": "evil",
                  "title": "Evil",
                  "url": "https://example.com/phish",
                  "icon": "apps",
                  "printable": false
                },
                {
                  "id": "insecure",
                  "title": "Insecure",
                  "url": "http://homework.cyeam.com/tools/pinyin",
                  "icon": "pinyin",
                  "printable": true
                },
                {
                  "id": "cyeam-pinyin",
                  "title": "看拼音写字",
                  "url": "https://homework.cyeam.com/tools/pinyin",
                  "icon": "pinyin",
                  "printable": true
                }
              ]
            }
        """.trimIndent()

        val tools = requireNotNull(StudyToolsCatalog.parseCatalog(json))
        assertEquals(listOf("cyeam-arithmetic", "cyeam-pinyin"), tools.map { it.id })
        assertEquals("Mental Math", tools[0].displayTitle(Locale.US))
        assertEquals("口算大通關", tools[0].displayTitle(Locale.TRADITIONAL_CHINESE))
        assertEquals("口算大通关", tools[0].displayTitle(Locale.SIMPLIFIED_CHINESE))
        assertEquals("看拼音写字", tools[1].displayTitle(Locale.US))
        assertTrue(tools[0].printable)
    }

    @Test fun rejectsEmptyOrInvalidCatalog() {
        assertNull(StudyToolsCatalog.parseCatalog("not json"))
        assertNull(StudyToolsCatalog.parseCatalog("""{"tools":[]}"""))
        assertNull(StudyToolsCatalog.parseCatalog("""{"tools":[{"id":"x","title":"X","url":"https://evil.com"}]}"""))
    }

    @Test fun validatesAllowedCyeamUrlsAndDerivesCatalogEndpoint() {
        assertTrue(StudyToolsCatalog.isAllowedToolUrl("https://homework.cyeam.com/tools/arithmetic"))
        assertTrue(StudyToolsCatalog.isAllowedToolUrl("https://www.cyeam.com/game/24"))
        assertFalse(StudyToolsCatalog.isAllowedToolUrl("https://notcyeam.com/tools"))
        assertFalse(StudyToolsCatalog.isAllowedToolUrl("http://homework.cyeam.com/tools"))

        assertEquals(
            "https://homework.cyeam.com/api/tools",
            StudyToolsCatalog.catalogUrlFor("https://homework.cyeam.com/tablet/v1/poll"),
        )
        assertEquals(
            StudyToolsCatalog.DEFAULT_CATALOG_URL,
            StudyToolsCatalog.catalogUrlFor("https://evil.example.com/tablet/v1/poll"),
        )
        assertNotNull(StudyToolsCatalog.catalogUrlFor(null))
    }
}
