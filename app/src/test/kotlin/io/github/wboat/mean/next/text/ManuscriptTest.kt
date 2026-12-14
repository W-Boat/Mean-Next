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
        assertEquals(Patch(1, 2, "又", 2, 2), doc.redo())
        assertEquals("春又来", doc.snapshot())
        assertEquals(3L, doc.revision)
        assertNull(doc.adopt(target, "又"))
        assertFalse(doc.canRedo)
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
        assertEquals(Patch(1, 0, "字", 2, 2), doc.redo())
        assertEquals(Patch(2, 0, "😀", 4, 4), doc.redo())
        assertTrue(doc.hasCompleteUtf16)
        assertEquals(Patch(4, 0, "。", 5, 5), doc.redo())
        assertEquals("甲字😀。乙", doc.snapshot())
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
            assertEquals(Patch(1, 2, "", 1, 1), doc.redo())
            assertEquals("甲乙", doc.snapshot())
        }
    }

    @Test fun undoDuringAnIncompleteEditRestoresValidTextAndResetsTheBoundary() {
        val doc = Manuscript("a", "文", 1, 1)
        doc.change(1, 0, "\uD83D")
        assertEquals("", doc.nearby())
        assertEquals("", doc.slice(0, 2))
        assertNull(doc.replace(1, 2, "字", 2, 2))
        assertEquals(Patch(1, 1, "", 1, 1), doc.undo())
        assertEquals("文", doc.snapshot())
        assertFalse(doc.canRedo)
        assertNull(doc.redo())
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
        assertEquals(Patch(1, 4, "你", 2, 2), doc.redo())
        assertEquals(Patch(2, 0, "好", 3, 3), doc.redo())
        assertEquals("0你好5", doc.snapshot())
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

    @Test fun typingMergesAcrossSelectionEchoesButNotMovementOrParagraphs() {
        val doc = Manuscript("a", "", 0, 0)
        for (text in listOf("甲", "😀", "乙")) {
            doc.change(doc.length, 0, text)
            doc.select(doc.length, doc.length)
            doc.composition(false)
        }
        doc.select(1, 1)
        doc.select(4, 4)
        doc.change(4, 0, "丙")
        doc.change(5, 0, "\n")
        doc.change(6, 0, "丁")
        doc.change(7, 0, "。")
        assertEquals(Patch(6, 2, "", 6, 6), doc.undo())
        assertEquals(Patch(5, 1, "", 5, 5), doc.undo())
        assertEquals(Patch(4, 1, "", 4, 4), doc.undo())
        assertEquals(Patch(0, 4, "", 0, 0), doc.undo())
        assertNull(doc.undo())
        assertEquals(Patch(0, 0, "甲😀乙", 4, 4), doc.redo())
    }

    @Test fun singleCharacterPasteAndBulkInsertionStandAlone() {
        val doc = Manuscript("a", "", 0, 0)
        doc.change(0, 0, "前")
        doc.boundary()
        doc.change(1, 0, "贴")
        doc.boundary()
        doc.change(2, 0, "后")
        doc.change(3, 0, "第二行\n😀")
        doc.change(9, 0, "尾")
        assertEquals(Patch(9, 1, "", 9, 9), doc.undo())
        assertEquals(Patch(3, 6, "", 3, 3), doc.undo())
        assertEquals(Patch(2, 1, "", 2, 2), doc.undo())
        assertEquals(Patch(1, 1, "", 1, 1), doc.undo())
        assertEquals("前", doc.snapshot())
    }

    @Test fun deletionMergesByDirectionAndPreservesSupplementaryCharacters() {
        val doc = Manuscript("a", "甲乙😀丙丁", 4, 4)
        doc.change(2, 2, "")
        doc.select(2, 2)
        doc.change(1, 1, "")
        doc.change(1, 1, "")
        doc.change(1, 1, "")
        assertEquals("甲", doc.snapshot())
        assertEquals(Patch(1, 0, "丙丁", 1, 1), doc.undo())
        assertEquals(Patch(1, 0, "乙😀", 4, 4), doc.undo())
        assertEquals("甲乙😀丙丁", doc.snapshot())
        assertEquals(Patch(1, 3, "", 1, 1), doc.redo())
        assertEquals(Patch(1, 2, "", 1, 1), doc.redo())
        assertEquals("甲", doc.snapshot())
    }

    @Test fun deletingALineBreakOrSelectionSeparatesBackspaces() {
        val doc = Manuscript("a", "甲乙\n丙丁", 5, 5)
        doc.change(4, 1, "")
        doc.change(3, 1, "")
        doc.change(2, 1, "")
        doc.change(1, 1, "")
        doc.select(1, 0)
        doc.change(0, 1, "")
        assertEquals(Patch(0, 0, "甲", 1, 0), doc.undo())
        assertEquals(Patch(1, 0, "乙", 2, 2), doc.undo())
        assertEquals(Patch(2, 0, "\n", 3, 3), doc.undo())
        assertEquals(Patch(3, 0, "丙丁", 5, 5), doc.undo())
    }

    @Test fun wordDeletionGroupsOnlyWithinOneParagraph() {
        val doc = Manuscript("a", "甲乙\n丙丁戊己", 7, 7)
        doc.change(5, 2, "")
        doc.change(3, 2, "")
        doc.change(1, 2, "")
        assertEquals(Patch(1, 0, "乙\n", 3, 3), doc.undo())
        assertEquals(Patch(3, 0, "丙丁戊己", 7, 7), doc.undo())
        assertEquals("甲乙\n丙丁戊己", doc.snapshot())
    }

    @Test fun pairWrappingReplaysItsOwnReverseSelectionEvenAfterNavigation() {
        val doc = Manuscript("a", "甲😀乙", 3, 1)
        val wrap = Patch(1, 2, "“😀”", 4, 2)
        assertEquals(wrap, doc.replace(1, 3, "“😀”", 4, 2))
        assertEquals("甲“😀”乙", doc.snapshot())
        assertEquals("😀", doc.target().text)
        doc.select(0, 0)
        assertEquals(Patch(1, 4, "😀", 3, 1), doc.undo())
        doc.select(4, 4)
        assertEquals(wrap, doc.redo())
        assertEquals(4, doc.start)
        assertEquals(2, doc.end)
        assertEquals(Patch(1, 4, "😀", 3, 1), doc.undo())
        assertEquals("甲😀乙", doc.snapshot())
    }

    @Test fun shortcutsLiteralAtAndAdoptionAreIndependentOfSurroundingTyping() {
        val doc = Manuscript("a", "", 0, 0)
        doc.change(0, 0, "甲")
        assertEquals(Patch(1, 0, "@", 2, 2), doc.replace(1, 1, "@", 2, 2))
        doc.change(2, 0, "乙")
        assertEquals(Patch(3, 0, "丙", 4, 4), doc.adopt(doc.target(), "丙"))
        doc.change(4, 0, "丁")
        assertEquals(Patch(5, 0, "《》", 6, 6), doc.replace(5, 5, "《》", 6, 6))
        doc.change(6, 0, "书")
        assertEquals("甲@乙丙丁《书》", doc.snapshot())
        assertEquals(Patch(6, 1, "", 6, 6), doc.undo())
        assertEquals(Patch(5, 2, "", 5, 5), doc.undo())
        for (i in 4 downTo 0) assertEquals(Patch(i, 1, "", i, i), doc.undo())
        assertNull(doc.undo())
        repeat(7) { assertTrue(doc.redo() != null) }
        assertEquals("甲@乙丙丁《书》", doc.snapshot())
    }

    @Test fun rejectedCommandsAndNoOpsKeepRedoButRealInputBranchesAfterReplay() {
        val doc = Manuscript("a", "😀", 2, 2)
        doc.change(2, 0, "甲")
        doc.boundary()
        doc.change(3, 0, "乙")
        doc.undo()
        doc.undo()
        doc.change(0, 2, "😀")
        assertNull(doc.replace(1, 1, "@", 2, 2))
        assertNull(doc.replace(0, 2, "\uD83D", 1, 1))
        assertNull(doc.replace(0, 2, "字", 3, 1))
        assertNull(doc.replace(2, 1, "字", 1, 1))
        assertNull(doc.replace(0, 2, "😀", 2, 2))
        doc.composition(true)
        assertNull(doc.replace(2, 2, "“”", 3, 3))
        doc.composition(false)
        assertEquals(4L, doc.revision)
        assertEquals(Patch(2, 0, "甲", 3, 3), doc.redo())
        assertTrue(doc.canRedo)
        doc.change(3, 0, "丙")
        assertNull(doc.redo())
        assertFalse(doc.canRedo)
        assertEquals(Patch(3, 1, "", 3, 3), doc.undo())
        assertEquals("😀甲", doc.snapshot())
        doc.replace(3, 3, "@", 4, 4)
        assertFalse(doc.canRedo)
        doc.undo()
        doc.adopt(doc.target(), "丁")
        assertFalse(doc.canRedo)
    }

    @Test fun nearbyAndSliceStayWithinParagraphAndCodePointBoundsAcrossTheGap() {
        val doc = Manuscript("a", "前段\r\n甲😀乙\n后段", 7, 7)
        doc.change(7, 0, "字")
        assertEquals("甲😀字", doc.nearby())
        assertEquals("😀字", doc.nearby(3))
        assertEquals("字", doc.nearby(2))
        assertEquals("", doc.nearby(0))
        assertEquals("😀字乙", doc.slice(5, 9))
        assertEquals("字乙", doc.slice(6, 9))
        assertEquals("甲", doc.slice(4, 6))
        assertEquals(doc.snapshot(), doc.slice(-1, Int.MAX_VALUE))
        assertEquals("", doc.slice(99, 1))
        val long = "文".repeat(300_000) + "😀尾\r\n"
        val tail = Manuscript("b", long, long.length, long.length)
        assertEquals(400, tail.nearby().length)
        assertEquals("😀尾", tail.nearby(3))
        assertEquals("尾", tail.nearby(2))
        tail.change(tail.length, 0, "\n")
        assertEquals("", tail.nearby())
    }

    @Test fun undoBudgetDropsOldestAndCannotCrossAnOversizedEdit() {
        val doc = Manuscript("a", "", 0, 0)
        repeat(130) {
            doc.boundary()
            doc.change(it, 0, "字")
        }
        repeat(128) { assertTrue(doc.undo() != null) }
        assertEquals("字字", doc.snapshot())
        assertFalse(doc.canUndo)
        repeat(128) { assertTrue(doc.redo() != null) }
        assertNull(doc.redo())
        repeat(128) { assertTrue(doc.undo() != null) }
        doc.change(1, 0, "多".repeat(262145))
        assertTrue(doc.canUndo)
        assertFalse(doc.canRedo)
        doc.change(1, 262145, "短")
        assertEquals("字短字", doc.snapshot())
        assertNull(doc.undo())
    }

    @Test fun oversizedPasteCanBeUndoneWithoutRetainingItOrReplayingAcrossIt() {
        val doc = Manuscript("a", "", 0, 0)
        doc.change(0, 0, "字")
        doc.change(1, 0, "多".repeat(262145))
        doc.change(doc.length, 0, "尾")
        doc.undo()
        assertTrue(doc.canRedo)
        assertEquals(Patch(1, 262145, "", 1, 1), doc.undo())
        assertFalse(doc.canRedo)
        assertEquals(Patch(0, 1, "", 0, 0), doc.undo())
        assertEquals(Patch(0, 0, "字", 1, 1), doc.redo())
        assertNull(doc.redo())
    }

    @Test fun undoAndRedoShareTheCharacterBudgetAndKeepTheNearestOperation() {
        val original = "甲".repeat(160_000)
        val pasted = "乙".repeat(160_000)
        val doc = Manuscript("a", original, original.length, 0)
        doc.change(0, original.length, "")
        doc.change(0, 0, pasted)
        assertEquals(Patch(0, pasted.length, "", 0, 0), doc.undo())
        assertFalse(doc.canUndo)
        assertTrue(doc.canRedo)
        assertEquals(Patch(0, 0, pasted, pasted.length, pasted.length), doc.redo())
        assertEquals(pasted, doc.snapshot())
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
        val docBeforeUndo = native
        for (expected in originals.asReversed()) {
            val patch = checkNotNull(doc.undo())
            native = native.replaceRange(patch.at, patch.at + patch.removed, patch.inserted)
            assertEquals(expected, native)
            assertEquals(expected, doc.snapshot())
        }
        assertFalse(doc.canUndo)
        for (expected in originals.drop(1) + docBeforeUndo) {
            val patch = checkNotNull(doc.redo())
            native = native.replaceRange(patch.at, patch.at + patch.removed, patch.inserted)
            assertEquals(expected, native)
            assertEquals(expected, doc.snapshot())
            assertEquals(patch.start, doc.start)
            assertEquals(patch.end, doc.end)
        }
        assertFalse(doc.canRedo)
    }
}
