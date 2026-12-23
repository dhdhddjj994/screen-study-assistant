package com.local.screenstudy.capture

import kotlin.math.abs

/** Keep text and choice labels in visual order even when OCR groups them into different blocks. */
internal object QuestionText {
    data class Fragment(val text: String, val left: Float, val centerY: Float, val height: Float)

    fun inReadingOrder(fragments: List<Fragment>): String {
        val rows = mutableListOf<String>()
        val row = mutableListOf<Fragment>()
        fun flush() {
            if (row.isEmpty()) return
            rows += row.sortedBy { it.left }.joinToString(" ") { it.text.trim() }
            row.clear()
        }
        for (part in fragments.sortedBy { it.centerY }) {
            if (part.text.isBlank()) continue
            val anchor = row.firstOrNull()
            if (anchor != null && abs(part.centerY - anchor.centerY) > minOf(part.height, anchor.height) * .45f) {
                flush()
            }
            row += part
        }
        flush()
        return rows.joinToString("\n")
    }

    private val controls = setOf("上一题", "下一题", "答题卡", "提交", "交卷", "提交试卷", "返回", "收藏", "关闭", "取消", "确定", "分享")
    private val whitespace = Regex("""\s+""")
    private val status = Regex("""(?:\d{1,2}[:：]\d{2}(?:[:：]\d{2})?|\d{1,3}%|[45]G|Wi-Fi)""", RegexOption.IGNORE_CASE)
    private val question = Regex("""[?？]|下列|以下|选择题|单选|多选|判断题|填空|哪[个项些]|多少|求出|计算|简述|请问|_{2,}|[（(]\s*[）)]|\d\s*[-+×÷*/=＝]\s*\d""")
    private val choiceTask = Regex("选择题|单选|多选|下列|哪[个项些]")
    private val option = Regex("""(?m)(?:^|\s)[（(]?([A-Ha-h])[.．、:：)）\s]""")

    // Ignore a screen containing only navigation and status indicators. Never strip words
    // out of a real question, which can itself contain button names, times or percentages.
    fun hasContent(text: String): Boolean = text.lineSequence().any { line ->
        line.trim().split(whitespace).any { word ->
            word.any { it.isLetterOrDigit() } && word !in controls && !status.matches(word)
        }
    }

    private fun choiceCount(text: String) =
        option.findAll(text).map { it.groupValues[1].uppercase() }.distinct().count()

    fun score(text: String): Int {
        if (!hasContent(text)) return 0
        val choices = choiceCount(text)
        val chars = text.count { it.isLetterOrDigit() }.coerceAtMost(240)
        return chars + (if (question.containsMatchIn(text)) 300 else 0) + choices * 80
    }

    fun needsMore(text: String): Boolean {
        if (text.length < 16) return true
        if (choiceTask.containsMatchIn(text)) return choiceCount(text) < 2
        return !question.containsMatchIn(text) && !option.containsMatchIn(text)
    }
}
