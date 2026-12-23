package com.local.screenstudy

import com.local.screenstudy.capture.QuestionText
import com.local.screenstudy.capture.QuestionText.Fragment
import org.junit.Assert.*
import org.junit.Test

class QuestionTextTest {
    @Test fun joinsChoiceLabelsToTheirOwnRowsInsteadOfUsingBlockOrder() {
        val rows = QuestionText.inReadingOrder(listOf(
            Fragment("A.", 10f, 50f, 20f), Fragment("B.", 10f, 80f, 20f),
            Fragment("42", 70f, 77f, 18f), Fragment("40", 70f, 47f, 18f),
            Fragment("6 × 7 =（ ）", 10f, 20f, 22f)
        ))
        assertEquals("6 × 7 =（ ）\nA. 40\nB. 42", rows)
    }

    @Test fun statusAndNavigationOnlyAreNotAQuestion() {
        assertEquals(0, QuestionText.score("12:30 5G 88%\n返回\n答题卡\n上一题 下一题\n提交试卷"))
        assertEquals(0, QuestionText.score(" \n ... "))
        assertTrue(QuestionText.hasContent("从12:30到14:30经过几小时"))
        assertTrue(QuestionText.hasContent("翻译：返回"))
        assertTrue(QuestionText.hasContent("6×7"))
    }

    @Test fun longerPageFurnitureDoesNotBeatMathOrMultipleChoice() {
        val noise = "课程学习中心 历史记录 错题本 练习模式 个人主页 学习进度".repeat(12)
        assertTrue(QuestionText.needsMore(noise))
        assertTrue(QuestionText.score("6 × 7 =") > QuestionText.score(noise))
        assertTrue(QuestionText.needsMore("单选题 下列哪一项描述是不正确的？请作答"))
        val stem = "下列哪个是质数？"
        assertTrue(QuestionText.score("$stem\nA. 4\nB. 5") > QuestionText.score(stem))
        assertFalse(QuestionText.needsMore("$stem\nA. 4\nB. 5"))
    }

    @Test fun lineBreaksAndNegationsArePreserved() {
        val lines = listOf("请选择", "不正确的一项", "A. -1", "B. +1")
        val fragments = lines.mapIndexed { index, text -> Fragment(text, 10f, index * 25f, 22f) }
        assertEquals(lines.joinToString("\n"), QuestionText.inReadingOrder(fragments.reversed()))
    }
}
