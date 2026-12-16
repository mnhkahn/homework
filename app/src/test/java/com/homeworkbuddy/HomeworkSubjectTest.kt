package com.homeworkbuddy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalTime

class HomeworkSubjectTest {
    @Test fun schoolAndWorkbookTitlesIdentifySubjectsWithoutTaskModes() {
        mapOf(
            "Y（语文）学校作业（2026-11-03）" to HomeworkSubject.CHINESE,
            "五三天天练·语文写两页" to HomeworkSubject.CHINESE,
            "S（数学）学校作业" to HomeworkSubject.MATH,
            "五三天天练·数学写两页" to HomeworkSubject.MATH,
            "E（英语）学校作业" to HomeworkSubject.ENGLISH,
            "体育：跳绳十分钟" to HomeworkSubject.SPORTS,
        ).forEach { (title, expected) -> assertEquals(title, expected, HomeworkSubject.fromTitle(title)) }
    }

    @Test fun activityTitlesAndEnglishLabelsHaveSubjectDecorations() {
        mapOf(
            "口算20题（要求列竖式，必须全对）" to HomeworkSubject.MATH,
            "背单词 KET Education" to HomeworkSubject.ENGLISH,
            "阅读课外书一篇" to HomeworkSubject.CHINESE,
            "跳绳10分钟" to HomeworkSubject.SPORTS,
            "English reading" to HomeworkSubject.ENGLISH,
            "Math homework" to HomeworkSubject.MATH,
            "PE homework" to HomeworkSubject.SPORTS,
        ).forEach { (title, expected) -> assertEquals(title, expected, HomeworkSubject.fromTitle(title)) }
    }

    @Test fun explicitSubjectWinsAndUnrelatedTitlesStayUnclassified() {
        assertEquals(HomeworkSubject.ENGLISH, HomeworkSubject.fromTitle("英语：阅读课外书一篇"))
        assertEquals(HomeworkSubject.CHINESE, HomeworkSubject.fromTitle("语文：抄写含英语字母的句子"))
        assertNull(HomeworkSubject.fromTitle("练琴20分钟"))
        assertNull(HomeworkSubject.fromTitle("完成学校作业"))
    }

    @Test fun descriptionSubjectNormalizesAliasesAndPreservesCustomValues() {
        mapOf(
            "学科：语文\n\n类型: 普通作业" to "语文",
            "打分结果：优\n预计用时：10\n\n学科: math\n\n作业类型：口算\n作业内容：\n1+1=" to "数学",
            "学科：道德与法治\n类型: 学校作业" to "政治",
            "学科：info-tech\n类型: 课程" to "信息技术",
            "subject: general_tech\n类型: 普通作业" to "通用技术",
            "学科：summary\n类型: 普通作业" to "总结",
            "学科：围棋\n类型: 课程" to "围棋",
            """{"type":"normal","subject":"physics","task":"第3页"}""" to "物理",
        ).forEach { (desc, expected) ->
            assertEquals(desc, expected, HomeworkTaskDetails.subject(desc))
        }
        assertNull(HomeworkTaskDetails.subject(""))
        assertNull(HomeworkTaskDetails.subject("类型: 普通作业\n作业内容: 复习"))
        assertNull(HomeworkTaskDetails.subject("类型: 阅读英语\n英语原文：\nSubject: Science"))
    }

    @Test fun subjectMetadataStaysOutOfRequirementsAndTaskContent() {
        val withReq = "作业要求：写清过程。\n学科：物理\n类型: 学校作业\n作业内容: 完成力学练习册第 3 页"
        assertEquals("写清过程。", HomeworkTaskDetails.requirements(withReq))
        assertEquals("物理", HomeworkTaskDetails.subject(withReq))
        assertEquals("完成力学练习册第 3 页", HomeworkTaskDetails.fromDescription(withReq).task)

        val arithmetic = "预计用时: 5\n\n学科：数学\n\n作业类型：口算\n1 + 2 =\n3 + 4 ="
        assertEquals("1 + 2 =\n3 + 4 =", HomeworkTaskDetails.fromDescription(arithmetic).task)
    }

    @Test fun fromTaskUsesExplicitSubjectBeforeTitleInference() {
        val explicitEnglish = HomeworkTask("1", "英语", "日常练习（第1天）", 15, LocalTime.NOON)
        val explicitPhysics = HomeworkTask("2", "物理", "阅读课外书一篇", 15, LocalTime.NOON)
        val fallbackMath = HomeworkTask("3", "作业", "口算20题", 15, LocalTime.NOON)
        assertEquals(HomeworkSubject.ENGLISH, HomeworkSubject.fromTask(explicitEnglish))
        assertNull(HomeworkSubject.fromTask(explicitPhysics))
        assertEquals(HomeworkSubject.MATH, HomeworkSubject.fromTask(fallbackMath))
    }
}
