package io.github.wboat.mean.next.ui

import androidx.compose.ui.graphics.Color
import io.github.wboat.mean.next.store.Draft
import io.github.wboat.mean.next.text.InkRange
import org.junit.Assert.*
import org.junit.Test

class HistoryCompareTest {
    private fun draft(text: String, vararg ink: InkRange) = Draft("a", text, 0, 0, 1L, ink = ink.toList())

    @Test fun comparesOnlyTheSamePaperRegardlessOfCursorAndDate() {
        val a = draft("今天")
        val unchanged = compareHistory(a, a.copy(start = 2, end = 2, updated = 9L))
        assertTrue(unchanged.sameInk && unchanged.sameText)
        assertThrows(IllegalArgumentException::class.java) { compareHistory(a, a.copy(id = "b")) }
    }

    @Test fun insertionDoesNotShiftLaterParagraphsAndDuplicatesMatchOnceEach() {
        val a = draft("第一段\r\n\r\n相同\n相同\n删去\n末段")
        val b = draft("第一段\n新增\n相同\n相同\n末段")
        val diff = compareHistory(a, b)
        assertEquals(1, diff.added)
        assertEquals(1, diff.removed)
        assertEquals(listOf(2, 4), diff.changes.map { it.number })
        assertEquals(listOf("新增", "删去"), diff.changes.map { (if (it.added) b else a).text.substring(it.range) })
        assertFalse(diff.grouped)
    }

    @Test fun hashCollisionAndSpacingDoNotInventMatchesOrEmptyParagraphs() {
        val a = draft("头\nAa\n尾")
        val b = draft("头\nBB\n尾")
        assertEquals("Aa".hashCode(), "BB".hashCode())
        assertEquals(2, compareHistory(a, b).changes.size)
        val spacing = compareHistory(a, draft("\n头\r\n \t\nAa\n尾\n"))
        assertFalse(spacing.sameText)
        assertTrue(spacing.changes.isEmpty())
        val cleared = compareHistory(a, draft("\t\r\n"))
        assertEquals(3, cleared.removed)
        assertEquals(0, cleared.added)
        assertEquals(3, compareHistory(draft(""), a).added)
    }

    @Test fun identicalTextCanHaveDifferentInkFarFromTheFirstPage() {
        val text = "甲".repeat(4000) + "🌙乙"
        val a = draft(text, InkRange(4000, 4002))
        val b = draft(text, InkRange(4002, 4003))
        val diff = compareHistory(a, b)
        assertTrue(diff.sameText)
        assertFalse(diff.sameInk)
        assertTrue(diff.changes.isEmpty())
        val range = requireNotNull(diff.inkExcerpt)
        val old = previewText(a, range, Color.Blue)
        val now = previewText(b, range, Color.Blue)
        assertEquals(old.text, now.text)
        assertEquals("🌙", old.spanStyles.single().let { old.text.substring(it.start, it.end) })
        assertEquals("乙", now.spanStyles.single().let { now.text.substring(it.start, it.end) })
    }

    @Test fun giantSingleParagraphShowsTheActualEditAndBoundsLayoutsWithoutSplittingPairs() {
        val prefix = "文" + "🌙".repeat(150_000)
        val before = draft(prefix + "甲")
        val after = draft(prefix + "乙")
        val diff = compareHistory(before, after)
        assertEquals(2, diff.changes.size)
        diff.changes.forEach { change ->
            val text = (if (change.added) after else before).text.substring(change.excerpt)
            assertTrue(text.length <= 242)
            assertFalse(text.first().isLowSurrogate())
            assertEquals(if (change.added) '乙' else '甲', text.last())
        }
        val parts = previewSections(before.text)
        assertTrue(parts.all { it.last - it.first < 1536 && !before.text[it.first].isLowSurrogate() })
        assertEquals(before.text, parts.joinToString("") { before.text.substring(it) })
    }

    @Test fun longManuscriptsTrimEqualEndsBeforeFallingBackToBoundedBlockComparison() {
        val prefix = "晨光\n".repeat(50_000)
        val suffix = "\n夜色".repeat(50_000)
        val localized = compareHistory(draft(prefix + "旧" + suffix), draft(prefix + "新" + suffix))
        assertFalse(localized.grouped)
        assertEquals(listOf(50_001, 50_001), localized.changes.map { it.number })
        val rewrite = compareHistory(draft(prefix), draft(suffix))
        assertTrue(rewrite.grouped)
        assertEquals(50_000, rewrite.removed)
        assertEquals(50_000, rewrite.added)
        assertEquals(64, rewrite.changes.size)
        assertTrue(rewrite.changes.any { it.added } && rewrite.changes.any { !it.added })
    }

    @Test fun manyDeletionsStillLeaveRoomToSeeTheSingleAddedParagraph() {
        val diff = compareHistory(draft("旧\n".repeat(100)), draft("新"))
        assertEquals(100, diff.removed)
        assertEquals(1, diff.added)
        assertEquals(64, diff.changes.size)
        assertTrue(diff.changes.last().added)
    }
}
