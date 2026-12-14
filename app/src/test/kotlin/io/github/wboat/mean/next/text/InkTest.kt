package io.github.wboat.mean.next.text

import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InkTest {
    @Test fun restoredInkIsDetachedSortedAndBoundedByWholeCharacters() {
        val saved = mutableListOf(InkRange(4, 99), InkRange(2, 3), InkRange(-1, 1), InkRange(3, 3), InkRange(1, 2))
        val doc = Manuscript("a", "甲😀乙丙", 0, 0, saved)
        saved.clear()
        val original = doc.ink
        assertEquals(listOf(InkRange(0, 3), InkRange(4, 5)), original)
        assertFalse(doc.containsInk(3, 4))
        assertFalse(doc.containsInk(1, 1))
        assertFalse(doc.containsInk(-5, 0))
        assertTrue(doc.containsInk(4, 2))
        assertTrue(doc.containsInk(5, 4))
        doc.change(0, 0, "新")
        assertEquals(listOf(InkRange(1, 4), InkRange(5, 6)), doc.ink)
        assertEquals(listOf(InkRange(0, 3), InkRange(4, 5)), original)
    }

    @Test fun adoptionSkipsJustTheSeparatorAndRewriteCanRestoreMixedText() {
        val doc = Manuscript("a", "引", 1, 1)
        doc.adopt(doc.target(), "\n甲😀\n乙")
        assertEquals(listOf(InkRange(2, 7)), doc.ink)
        doc.adopt(doc.target(), "丙")
        assertEquals(listOf(InkRange(2, 8)), doc.ink)
        doc.select(5, 0)
        doc.adopt(doc.target(), "合")
        assertEquals("合\n乙丙", doc.snapshot())
        assertEquals(listOf(InkRange(0, 4)), doc.ink)
        doc.undo()
        assertEquals(5 to 0, doc.start to doc.end)
        assertEquals(listOf(InkRange(2, 8)), doc.ink)
        doc.undo()
        assertEquals(listOf(InkRange(2, 7)), doc.ink)
        doc.undo()
        assertTrue(doc.ink.isEmpty())
        repeat(3) { doc.redo() }
        assertEquals(listOf(InkRange(0, 4)), doc.ink)
    }

    @Test fun typingSplitsThenDeletingAWholeHumanRunRejoinsInk() {
        val doc = Manuscript("a", "甲乙", 1, 1, listOf(InkRange(0, 2)))
        doc.change(1, 0, "我")
        doc.change(2, 0, "写")
        val mixed = listOf(InkRange(0, 1), InkRange(3, 4))
        assertEquals(mixed, doc.ink)
        doc.change(2, 1, "")
        doc.change(1, 1, "")
        assertEquals(listOf(InkRange(0, 2)), doc.ink)
        doc.undo()
        assertEquals(mixed, doc.ink)
        doc.undo()
        assertEquals(listOf(InkRange(0, 2)), doc.ink)
        doc.redo()
        assertEquals(mixed, doc.ink)
        doc.redo()
        assertEquals(listOf(InkRange(0, 2)), doc.ink)
    }

    @Test fun groupedForwardAndBackwardDeletesRestoreAlternatingRunsInOrder() {
        val original = listOf(InkRange(0, 2), InkRange(3, 5), InkRange(6, 7))
        for (backward in listOf(false, true)) {
            val caret = if (backward) 6 else 1
            val doc = Manuscript("a", "0123456", caret, caret, original)
            repeat(5) { doc.change(if (backward) doc.end - 1 else doc.end, 1, "") }
            assertEquals("06", doc.snapshot())
            assertEquals(listOf(InkRange(0, 2)), doc.ink)
            assertEquals(Patch(1, 0, "12345", caret, caret), doc.undo())
            assertEquals(original, doc.ink)
            assertFalse(doc.canUndo)
            doc.redo()
            assertEquals(listOf(InkRange(0, 2)), doc.ink)
        }
    }

    @Test fun expandingCompositionAndCancellationRestoreEachOriginalRun() {
        val original = listOf(InkRange(0, 2), InkRange(3, 4), InkRange(5, 7))
        val doc = Manuscript("a", "0123456", 5, 2, original)
        for (cancel in listOf(true, false)) {
            doc.select(5, 2)
            doc.composition(true)
            doc.change(2, 3, "n")
            doc.change(3, 0, "i")
            doc.change(1, 4, if (cancel) "12345" else "你")
            doc.composition(false)
            if (cancel) {
                assertFalse(doc.canUndo)
            } else {
                assertEquals(listOf(InkRange(0, 1), InkRange(2, 3)), doc.ink)
                assertEquals(Patch(1, 1, "12345", 5, 2), doc.undo())
            }
            assertEquals("0123456", doc.snapshot())
            assertEquals(original, doc.ink)
        }
        doc.redo()
        assertEquals("0你6", doc.snapshot())
        assertEquals(listOf(InkRange(0, 1), InkRange(2, 3)), doc.ink)
    }

    @Test fun changingOneHalfOfAnEmojiNeverLeavesHalfAnInkMark() {
        val original = listOf(InkRange(1, 3))
        val doc = Manuscript("a", "甲😀乙", 3, 1, original)
        doc.change(2, 1, "")
        doc.change(2, 0, "\uDE00")
        assertEquals(original, doc.ink)
        assertNull(doc.undo())
        doc.change(2, 1, "\uDE01")
        assertEquals("甲😁乙", doc.snapshot())
        assertTrue(doc.ink.isEmpty())
        doc.undo()
        assertEquals("甲😀乙", doc.snapshot())
        assertEquals(original, doc.ink)
        doc.redo()
        assertTrue(doc.ink.isEmpty())
    }

    @Test fun wrappingFormattingAndMovingPreserveCopiedCharactersOnly() {
        val original = listOf(InkRange(0, 1), InkRange(2, 4), InkRange(5, 6))
        val doc = Manuscript("a", "甲乙😀\n丙", 4, 0, original)
        doc.replace(0, 4, "“甲乙😀”", 5, 1)
        assertEquals(listOf(InkRange(1, 2), InkRange(3, 5), InkRange(7, 8)), doc.ink)
        doc.replace(0, 6, "甲乙😀", 4, 0)
        assertEquals(original, doc.ink)
        doc.replace(0, 6, "# 甲**乙😀**\n  丙", 13, 0)
        assertEquals(listOf(InkRange(2, 3), InkRange(6, 8), InkRange(13, 14)), doc.ink)
        doc.undo()
        assertEquals(original, doc.ink)
        doc.replace(0, 6, "丙\n甲乙😀", 2, 6)
        assertEquals(listOf(InkRange(0, 1), InkRange(2, 3), InkRange(4, 6)), doc.ink)
        doc.undo()
        assertEquals(original, doc.ink)
        assertEquals(4 to 0, doc.start to doc.end)
    }

    @Test fun explicitRelativeInkCanSwapIdenticalParagraphsOrRemoveAttribution() {
        val doc = Manuscript("a", "前甲\n甲后", 4, 1, listOf(InkRange(0, 2)))
        val moved = listOf(InkRange(2, 3))
        assertEquals(Patch(1, 3, "甲\n甲", 1, 4), doc.replace(1, 4, "甲\n甲", 1, 4, inkOverride = moved))
        assertEquals(listOf(InkRange(0, 1), InkRange(3, 4)), doc.ink)
        assertNull(doc.replace(1, 4, "甲\n甲", 1, 4, moved))
        doc.undo()
        assertEquals(4 to 1, doc.start to doc.end)
        assertEquals(listOf(InkRange(0, 2)), doc.ink)
        doc.redo()
        assertEquals(1 to 4, doc.start to doc.end)
        assertEquals(listOf(InkRange(0, 1), InkRange(3, 4)), doc.ink)
        doc.replace(1, 4, "甲\n甲", 4, 4, emptyList())
        assertEquals(listOf(InkRange(0, 1)), doc.ink)
    }

    @Test fun randomMixedEditsAndReplayMatchAPerUnitReference() {
        val random = Random(422)
        val doc = Manuscript("a", "", 0, 0)
        val history = mutableListOf("" to "")
        fun verify(expected: Pair<String, String>) {
            assertEquals(expected.first, doc.snapshot())
            val flags = CharArray(doc.length) { '-' }
            for (range in doc.ink) flags.fill('+', range.start, range.end)
            assertEquals(expected.second, flags.concatToString())
            assertTrue(doc.ink.zipWithNext().all { (left, right) -> left.end < right.start })
        }
        repeat(100) { i ->
            val (text, flags) = history.last()
            val a = random.nextInt(text.length + 1)
            val b = a + random.nextInt(minOf(8, text.length - a) + 1)
            val ai = random.nextBoolean()
            val insertion = "[$i]" + "文".repeat(random.nextInt(7))
            doc.select(b, a)
            if (ai) doc.adopt(doc.target(), insertion) else doc.change(a, b - a, insertion)
            val marks = (if (ai) "+" else "-").repeat(insertion.length)
            history.add(text.replaceRange(a, b, insertion) to flags.replaceRange(a, b, marks))
            verify(history.last())
        }
        for (state in history.dropLast(1).asReversed()) { doc.undo(); verify(state) }
        for (state in history.drop(1)) { doc.redo(); verify(state) }
    }
}
