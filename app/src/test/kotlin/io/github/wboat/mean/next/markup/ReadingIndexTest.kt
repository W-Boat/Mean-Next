package io.github.wboat.mean.next.markup

import io.github.wboat.mean.next.text.InkRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingIndexTest {
    @Test fun projectionHidesSyntaxAndDestinationsWithoutLosingSourceOrProvenance() {
        val raw = "> ## **风🌱** [山](https://example.invalid/(a)) ![图](file:///x) ##"
        val start = 3071
        val ai = listOf(InkRange(start + raw.indexOf('风'), start + raw.indexOf('山') + 1))
        val row = readingText(raw, start, ReadingKind.PARAGRAPH, ai)
        assertEquals("风🌱 山 图", row.text)
        assertEquals(2, row.marks.single { it.kind == Kind.HEADING }.value)
        assertEquals(1, row.marks.single { it.kind == Kind.QUOTE }.value)
        assertEquals(2, row.marks.count { it.kind == Kind.LINK })
        assertEquals(start + raw.indexOf('风'), row.sourceAt(0))
        assertEquals(start + raw.indexOf("🌱"), row.sourceAt(2))
        assertEquals(start + raw.indexOf('山'), row.sourceAt(row.text.indexOf('山')))
        assertEquals(start + raw.indexOf('图') + 1, row.sourceAt(row.text.length))
        assertEquals(row.text.indexOf('图'), row.displayAt(start + raw.indexOf('图')))
        val mark = row.marks.single { it.kind == Kind.AI }
        assertEquals("风🌱 山", row.text.substring(mark.start, mark.end))
        val plain = readingText(raw, start, ReadingKind.PLAIN, ai)
        assertEquals(raw, plain.text)
        assertEquals(Kind.AI, plain.marks.single().kind)
    }

    @Test fun tasksEscapesAndInlineCodeKeepTheirMeaning() {
        fun row(raw: String) = readingText(raw, 0, ReadingKind.PARAGRAPH, emptyList())
        val done = row("- [x] 已完成")
        assertEquals("☑ 已完成", done.text)
        assertEquals(6, done.sourceAt(2))
        assertTrue(done.marks.any { it.kind == Kind.STRIKE })
        assertEquals("☐ 待办", row("+ [ ] 待办").text)
        assertEquals("• 无序", row("* 无序").text)
        assertEquals("13. 有序", row("13. 有序").text)
        assertEquals("*字* \\*", row("\\*字\\* `\\*`").text)
        assertEquals("[未完成](目标", row("[未完成](目标").text)
        assertEquals("", row("---").text)
        assertEquals(0, row("").sourceAt(0))
    }

    @Test fun lazyTableRowsSkipDividerAndKeepSourceOffsetsForEscapesLinksAndCode() {
        val raw = "开头\n| 名 | 说明 |\n| :--- | ---: |\n| A\\|B | `a|b` |\n| C | [山](x|y) |\n结束"
        val index = readingIndex(raw, true)
        val rows = index.filter { it.kind == ReadingKind.TABLE }
        assertEquals(3, rows.size)
        assertTrue(rows.all { it.group == rows[0].start && it.columns == 2 })
        fun cells(row: ReadingBlock) = tableCells(raw, row.start, row.end).map {
            readingText(raw.substring(it), it.first, ReadingKind.TABLE, emptyList())
        }
        assertEquals(listOf("A|B", "a|b"), cells(rows[1]).map { it.text })
        assertEquals(raw.indexOf('山'), cells(rows[2]).last().sourceAt(0))
        assertEquals(rows[2], index[index.indexAt(raw.indexOf('山'))])
        assertEquals(ReadingKind.PARAGRAPH, index.last().kind)
        assertTrue(readingIndex(raw, false).all { it.kind == ReadingKind.PLAIN })
    }

    @Test fun fencedCodeSharesOneCopyRangeEvenWhenChunkedOrUnclosed() {
        val body = "# literal\r\n```\r\n" + "**a**\r\n".repeat(450) + "末尾"
        val raw = "````kotlin\r\n$body\r\n````\r\n# 结束"
        val index = readingIndex(raw, true)
        val code = index.dropLast(1)
        assertTrue(code.size > 1)
        assertTrue(code.all { it.kind == ReadingKind.CODE && it.end - it.start <= 1536 })
        assertTrue(code.all { raw.substring(it.start, it.end).count { ch -> ch == '\n' } < 48 })
        for (block in code) assertEquals(body, raw.substring(block.group, block.limit))
        assertEquals(ReadingKind.PARAGRAPH, index.last().kind)
        val open = "~~~\n# 甲\n**乙**"
        val block = readingIndex(open, true).single()
        assertEquals("# 甲\n**乙**", open.substring(block.start, block.end))
        assertEquals(ReadingKind.CODE, block.kind)
    }

    @Test fun largeParagraphUsesBoundedLiteralPiecesWithStableUnicodeBoundaries() {
        val raw = ("中".repeat(1535) + "🌱").repeat(200)
        val blocks = readingIndex(raw, true)
        assertEquals(raw, blocks.joinToString("") { raw.substring(it.start, it.end) })
        for (block in blocks) {
            assertTrue(block.end - block.start in 1..1536)
            assertFalse(raw[block.start].isLowSurrogate())
            assertEquals(block, blocks[blocks.indexAt(block.start)])
        }
        assertEquals(blocks.lastIndex, blocks.indexAt(raw.length))
        assertEquals(listOf(0, 1, 2), readingIndex("\n\n", true).map { it.start })
        assertEquals(0, readingIndex("", true).single().start)
    }
}
