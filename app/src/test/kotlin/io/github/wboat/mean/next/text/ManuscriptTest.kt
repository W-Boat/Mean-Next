package io.github.wboat.mean.next.text

import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ManuscriptTest {
    @Test fun targetTracksTheOriginalRangeAndUndoRestoresTheSelectionBeforeAdoption() {
        val doc = Manuscript("a", "春去秋来", 3, 1)
        val target = doc.target()
        assertEquals(Target("a", 0L, 1, 3, "去秋"), target)
        doc.select(4, 2)
        assertEquals(Patch(1, 2, "又", 2, 2), doc.adopt(target, "又"))
        assertEquals("春又来", doc.snapshot())
        assertEquals(1L, doc.revision)
        assertNull(doc.adopt(target, "又"))
        assertEquals(Patch(1, 1, "去秋", 4, 2), doc.undo())
        assertEquals("春去秋来", doc.snapshot())
        assertEquals(4, doc.start)
        assertEquals(2, doc.end)
        assertEquals(2L, doc.revision)
        assertNull(doc.adopt(target, "又"))
        assertNull(doc.undo())
    }

    @Test fun rejectedCandidatesLeaveTheSessionIntact() {
        val doc = Manuscript("a", "清晨", 0, 1)
        val target = doc.target()
        assertNull(doc.adopt(target.copy(id = "b"), "今"))
        assertNull(doc.adopt(target.copy(text = "凌"), "今"))
        assertNull(doc.adopt(target.copy(end = Int.MAX_VALUE), "今"))
        assertNull(doc.adopt(target.copy(start = -1), "今"))
        assertNull(doc.adopt(target, ""))
        assertNull(doc.adopt(target, "清"))
        assertNull(doc.adopt(target, "\uD83D"))
        assertNull(doc.adopt(target, "\uDE00"))
        assertEquals(target, doc.target())
        assertFalse(doc.canUndo)
        doc.change(2, 0, "。")
        assertNull(doc.adopt(target, "今"))
        assertEquals("清晨。", doc.snapshot())
        assertEquals(Patch(2, 1, "", 0, 1), doc.undo())
    }

    @Test fun caretInsertionAndReverseSelectionRespectUtf16Boundaries() {
        val doc = Manuscript("a", "甲😀乙", 2, 2)
        assertEquals(Target("a", 0, 1, 1, ""), doc.target())
        assertNull(doc.adopt(Target("a", 0, 2, 2, ""), "字"))
        assertEquals(Patch(1, 0, "🌙", 3, 3), doc.adopt(doc.target(), "🌙"))
        assertEquals("甲🌙😀乙", doc.snapshot())
        assertEquals(Patch(1, 2, "", 1, 1), doc.undo())
        doc.select(2, 1)
        assertEquals(3, doc.start)
        assertEquals(1, doc.end)
        assertEquals("😀", doc.target().text)
        doc.select(-10, 99)
        assertEquals("甲😀乙", doc.target().text)
    }

    @Test fun restoringTheOriginalHalfPairLeavesNoIntermediateUndoStep() {
        val doc = Manuscript("a", "😀", 0, 0)
        doc.change(1, 1, "")
        assertEquals("\uD83D", doc.snapshot())
        doc.change(1, 0, "\uDE00")
        assertEquals("😀", doc.snapshot())
        doc.change(0, 2, "😀")
        assertEquals(2L, doc.revision)
        assertNull(doc.undo())
        assertEquals("😀", doc.snapshot())
    }

    @Test fun typingBothSurrogatesSeparatelyUndoesAsOneEvenAcrossCompositionEnd() {
        val doc = Manuscript("a", "甲乙", 1, 1)
        doc.change(1, 0, "字")
        doc.composition(true)
        doc.change(2, 0, "\uD83D")
        assertEquals("甲字\uD83D乙", doc.snapshot())
        assertFalse(doc.hasCompleteUtf16)
        assertNull(doc.adopt(doc.target(), "改"))
        doc.composition(false)
        doc.change(3, 0, "\uDE00")
        assertEquals("甲字😀乙", doc.snapshot())
        assertTrue(doc.hasCompleteUtf16)
        doc.change(4, 0, "。")
        assertEquals(Patch(4, 1, "", 4, 4), doc.undo())
        assertEquals(Patch(2, 2, "", 2, 2), doc.undo())
        assertEquals("甲字乙", doc.snapshot())
        assertEquals(Patch(1, 1, "", 1, 1), doc.undo())
        assertEquals("甲乙", doc.snapshot())
    }

    @Test fun deletingBothHalvesInEitherOrderRestoresTheWholePairAndSelection() {
        for (first in 1..2) {
            val doc = Manuscript("a", "甲😀乙", 3, 1)
            doc.change(first, 1, "")
            assertEquals(if (first == 1) "甲\uDE00乙" else "甲\uD83D乙", doc.snapshot())
            doc.change(1, 1, "")
            assertEquals("甲乙", doc.snapshot())
            assertEquals(Patch(1, 0, "😀", 3, 1), doc.undo())
            assertEquals("甲😀乙", doc.snapshot())
            assertTrue(Charsets.UTF_8.newEncoder().canEncode(doc.snapshot()))
            assertFalse(doc.canUndo)
        }
    }

    @Test fun undoDuringAnIncompleteEditRestoresValidTextAndResetsTheBoundary() {
        val doc = Manuscript("a", "文", 1, 1)
        doc.change(1, 0, "\uD83D")
        assertEquals(Patch(1, 1, "", 1, 1), doc.undo())
        assertEquals("文", doc.snapshot())
        assertEquals(Patch(1, 0, "稿", 2, 2), doc.adopt(doc.target(), "稿"))
        assertEquals(Patch(1, 1, "", 1, 1), doc.undo())
    }

    @Test fun composingEditsCanExtendBothEndsAndUndoInOneStep() {
        val doc = Manuscript("a", "012345", 4, 2)
        doc.composition(true)
        doc.change(2, 2, "n")
        doc.composition(true)
        doc.change(3, 0, "i")
        doc.change(1, 4, "你")
        doc.composition(false)
        assertEquals("0你5", doc.snapshot())
        doc.change(2, 0, "好")
        assertEquals(Patch(2, 1, "", 2, 2), doc.undo())
        assertEquals(Patch(1, 1, "1234", 4, 2), doc.undo())
        assertEquals("012345", doc.snapshot())
        assertFalse(doc.canUndo)
    }

    @Test fun cancellationAndAdoptionDoNotMergeWithPreviousTyping() {
        val doc = Manuscript("a", "", 0, 0)
        doc.change(0, 0, "甲")
        doc.composition(true)
        doc.change(1, 0, "x")
        doc.change(1, 1, "")
        doc.change(1, 0, "乙")
        assertEquals(Patch(2, 0, "丙", 3, 3), doc.adopt(doc.target(), "丙"))
        assertEquals(Patch(2, 1, "", 2, 2), doc.undo())
        assertEquals(Patch(1, 1, "", 1, 1), doc.undo())
        assertEquals(Patch(0, 1, "", 0, 0), doc.undo())
        assertNull(doc.undo())
    }

    @Test fun undoBudgetDropsOldestAndCannotCrossAnOversizedEdit() {
        val doc = Manuscript("a", "", 0, 0)
        repeat(130) { doc.change(it, 0, "字") }
        repeat(128) { assertTrue(doc.undo() != null) }
        assertEquals("字字", doc.snapshot())
        assertFalse(doc.canUndo)
        doc.change(1, 0, "多".repeat(262145))
        assertTrue(doc.canUndo)
        doc.change(1, 262145, "短")
        assertEquals("字短字", doc.snapshot())
        assertNull(doc.undo())
    }

    @Test fun gapMovesAndGrowthMatchPlainStringReplacementsAndInversePatches() {
        val random = Random(843)
        var native = "头尾"
        val doc = Manuscript("a", native, 0, 0)
        val originals = mutableListOf<String>()
        repeat(100) { i ->
            originals.add(native)
            val at = random.nextInt(native.length + 1)
            val count = minOf(native.length - at, random.nextInt(6))
            val text = "[$i]" + "文".repeat(random.nextInt(30))
            doc.change(at, count, text)
            native = native.replaceRange(at, at + count, text)
            assertEquals(native.length, doc.length)
            assertEquals(native, doc.snapshot())
            doc.select(native.length, 0)
            assertEquals(native, doc.target().text)
        }
        for (expected in originals.asReversed()) {
            val patch = checkNotNull(doc.undo())
            native = native.replaceRange(patch.at, patch.at + patch.removed, patch.inserted)
            assertEquals(expected, native)
            assertEquals(expected, doc.snapshot())
        }
        assertFalse(doc.canUndo)
    }
}
