package io.github.wboat.mean.next.revision

import io.github.wboat.mean.next.text.Manuscript
import io.github.wboat.mean.next.text.TextChange
import org.junit.Assert.*
import org.junit.Test

class FormattingTest {
    private val rules = Rules(indent = Indent.Two, gap = true)
    private fun String.applyEdits(edits: List<TextChange>): String = buildString {
        var previous = 0
        for (edit in edits) {
            assertTrue(edit.start >= previous)
            append(this@applyEdits, previous, edit.start)
            append(edit.value)
            previous = edit.end
        }
        append(this@applyEdits, previous, this@applyEdits.length)
    }

    @Test fun headingsUseOriginalPositionsAndIgnoreFencesIndentedCodeAndFalseClosers() {
        val raw = "序言\r\n第一卷 雪\n第十二章 风\n# 标题 #\r\n    # 代码\n````kt\n# 隐藏\n```\n第二章\n````尾\n# 仍隐藏\n````\n" +
            "小节\n---\n~~~\n# 例子\n~~~\n## 末章\n#无空格\n####### 太深\n~~~\n# 未关闭"
        val headings = raw.outline(true)
        assertEquals(listOf("序言", "第一卷 雪", "第十二章 风", "标题", "小节", "末章"), headings.map { it.title })
        assertEquals(listOf(1, 1, 2, 1, 2, 2), headings.map { it.level })
        assertEquals(listOf(1, 2, 3, 4, 13, 18), headings.map { it.line })
        assertEquals(raw.indexOf("## 末章"), headings.last().start)
        assertEquals(listOf("序言", "第一卷 雪", "第十二章 风"), raw.outline(false).map { it.title })
    }

    @Test fun mixedRulesOnlyTouchWhitespacePreserveCrLfAndUndoTogether() {
        val raw = "第２章 初见\r\n 一A2三 \r\n\t\r\n\r\n\r\n　风🌙雨B\t"
        val edits = raw.formatEdits(false, Bounds(0, raw.length), rules)
        for (edit in edits) {
            assertTrue(raw.substring(edit.start, edit.end).isBlank())
            assertTrue(edit.value.isBlank())
        }
        val formatted = raw.applyEdits(edits)
        assertEquals("第２章 初见\r\n　　一 A2 三\r\n\r\n　　风🌙雨 B", formatted)
        assertTrue(formatted.formatEdits(false, Bounds(0, formatted.length), rules).isEmpty())
        val book = Manuscript("id", raw, 1, 3)
        assertNotNull(book.applyChanges(edits))
        assertEquals(formatted, book.snapshot())
        assertNotNull(book.undo())
        assertEquals(raw, book.snapshot())
    }

    @Test fun chineseTitleRemainsAHeadingWhenSpacingArabicNumerals() {
        val raw = "第1章 初雪\n第 2 章 立春\n第一回见他，是在下雪的晚上。"
        val text = raw.applyEdits(raw.formatEdits(false, Bounds(0, raw.length), rules))
        assertEquals(listOf("第 1 章 初雪", "第 2 章 立春"), text.outline(false).map { it.title })
        assertTrue(text.formatEdits(false, Bounds(0, text.length), rules).isEmpty())
    }

    @Test fun markdownOnlyFormatsProseAndRetainsHardBreaksAndNestedUrls() {
        val untouched = "# 第A章\n> 摘A录\n- 列B表\n    代C码  \n甲A|乙B\n---|---\n中A|文B\n" +
            "~~~kt\n  字A  \n\n\n~~~\n[ref]: https://a.cn/字B\n"
        val raw = untouched + "中A `例X` 与[字A](https://x.cn/甲B(a))及<https://b/乙B>  \n" +
            "甲3\\\n乙Z https://a.cn/文B "
        val expected = untouched + "　　中 A `例X` 与[字A](https://x.cn/甲B(a))及<https://b/乙B>  \n" +
            "　　甲 3\\\n　　乙 Z https://a.cn/文B"
        assertEquals(expected, raw.applyEdits(raw.formatEdits(true, Bounds(0, raw.length), rules)))
    }

    @Test fun selectionInsideFenceCannotBleedIntoAdjacentLinesOrCutAnEmoji() {
        val raw = "甲A\n```\n字B  \n```\n　　𠀀C 文D\n乙Z"
        val range = Bounds(raw.indexOf("字"), raw.indexOf("D"))
        val edits = raw.formatEdits(true, range, rules.copy(indent = Indent.Remove))
        assertEquals("甲A\n```\n字B  \n```\n𠀀 C 文D\n乙Z", raw.applyEdits(edits))
        assertTrue(edits.all { it.start >= range.start && it.end <= range.end })
        assertTrue(raw.formatEdits(true, Bounds(0, 0), rules).isEmpty())
    }

    @Test fun longOutlineAndFormattingIncludeLastLine() {
        for (size in listOf(100_000, 300_000)) {
            val text = "# 章\n字A \n\n\n".repeat(size / 10)
            assertEquals(size, text.length)
            val titles = text.outline(true)
            assertEquals(size / 10, titles.size)
            assertEquals(size - 10, titles.last().start)
            val edits = text.formatEdits(true, Bounds(0, size), rules)
            assertEquals(4 * size / 10, edits.size)
            assertEquals(size, edits.last().end)
        }
    }
}
