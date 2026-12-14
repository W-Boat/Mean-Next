package io.github.wboat.mean.next.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchTest {
    @Test fun mixedChangesCarryOnlyUntouchedInkAndReplayAsOneDirectionalSelection() {
        val original = "A甲  乙😀丙Z"
        val ink = listOf(InkRange(1, 8))
        val doc = Manuscript("a", original, 8, 1, ink)
        val edits = listOf(
            TextChange(0, 1, "A"), TextChange(1, 1, "("), TextChange(2, 4, " "),
            TextChange(4, 5, "乙"), TextChange(7, 8, "丁"), TextChange(8, 8, ")"),
        )
        val patch = Patch(1, 7, "(甲 乙😀丁)", 9, 2)
        val after = listOf(InkRange(2, 3), InkRange(4, 7))
        assertFalse(doc.exceedsUndoLimit(edits))
        assertEquals(patch, doc.applyChanges(edits))
        assertEquals(1L, doc.revision)
        assertEquals("A(甲 乙😀丁)Z", doc.snapshot())
        assertEquals(after, doc.ink)
        assertEquals(3, doc.counts().ai)
        doc.select(0, 0)
        assertEquals(Patch(1, 8, "甲  乙😀丙", 8, 1), doc.undo())
        assertFalse(doc.canUndo)
        assertEquals(original, doc.snapshot())
        assertEquals(ink, doc.ink)
        assertEquals(4, doc.counts().ai)
        doc.select(0, 0)
        assertEquals(patch, doc.redo())
        assertEquals(after, doc.ink)
        assertEquals(9 to 2, doc.start to doc.end)
    }

    @Test fun insertionsAtOneOffsetKeepOrderAndStartANewUndoGroup() {
        val doc = Manuscript("a", "甲乙", 1, 1, listOf(InkRange(0, 2)))
        doc.change(1, 0, "手")
        assertEquals(Patch(2, 0, "写字", 4, 4), doc.applyChanges(listOf(
            TextChange(2, 2, "写"), TextChange(2, 2, "字"),
        )))
        assertEquals("甲手写字乙", doc.snapshot())
        assertEquals(listOf(InkRange(0, 1), InkRange(4, 5)), doc.ink)
        doc.change(4, 0, "。")
        doc.undo()
        doc.undo()
        assertEquals("甲手乙", doc.snapshot())
        doc.undo()
        assertEquals(listOf(InkRange(0, 2)), doc.ink)
    }

    @Test fun invalidOrNetUnchangedBatchCannotPartiallyCommitOrEraseRedo() {
        val doc = Manuscript("a", "甲😀乙", 4, 0, listOf(InkRange(0, 4)))
        doc.change(4, 0, "尾")
        doc.undo()
        val before = doc.freeze()
        val head = TextChange(0, 1, "新")
        for (edits in listOf(
            emptyList(), listOf(TextChange(0, 1, "甲")), listOf(head, TextChange(0, 3, "")),
            listOf(TextChange(3, 4, "字"), head), listOf(head, TextChange(1, 2, "")),
            listOf(head, TextChange(3, 4, "\uDE00")), listOf(head, TextChange(3, Int.MAX_VALUE, "")),
            listOf(TextChange(0, 0, "甲"), TextChange(0, 1, "")),
        )) assertNull(doc.applyChanges(edits))
        doc.composition(true)
        assertNull(doc.applyChanges(listOf(head)))
        doc.composition(false)
        assertSame(before, doc.freeze())
        assertEquals(4 to 0, doc.start to doc.end)
        assertEquals(listOf(InkRange(0, 4)), doc.ink)
        assertTrue(doc.canRedo)
        doc.redo()
        assertEquals("甲😀乙尾", doc.snapshot())
    }

    @Test fun predictBothSidesOfTheUndoBudgetAndProtectTheUnchangedMiddle() {
        val limit = 256 * 1024
        val original = "字".repeat(300_000)
        val doc = Manuscript("a", original, 0, 0, listOf(InkRange(0, original.length)))
        doc.change(doc.length, 0, "尾")
        assertFalse(doc.exceedsUndoLimit(listOf(TextChange(0, limit, ""))))
        assertFalse(doc.exceedsUndoLimit(listOf(TextChange(0, 1, "改"), TextChange(299_999, 300_000, "字"))))
        val across = listOf(TextChange(0, 1, "前"), TextChange(299_999, 300_000, "后"))
        assertTrue(doc.exceedsUndoLimit(across))
        assertTrue(doc.canUndo)
        assertTrue(doc.applyChanges(across) != null)
        assertEquals(listOf(InkRange(1, 299_999)), doc.ink)
        assertFalse(doc.canUndo)
        assertFalse(doc.canRedo)
        val large = listOf(TextChange(0, 1, "大".repeat(limit + 1)))
        assertTrue(doc.exceedsUndoLimit(large))
        assertTrue(doc.applyChanges(large) != null)
        assertFalse(doc.canUndo)
    }
}
