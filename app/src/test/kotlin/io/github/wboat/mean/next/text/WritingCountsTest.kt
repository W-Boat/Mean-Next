package io.github.wboat.mean.next.text

import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class WritingCountsTest {
    @Test fun countsGraphemesAndFiltersPunctuationInBodySelectionAndInk() {
        val prefix = " \t中　"
        val emoji = "e\u0301👍🏽👨‍👩‍👧‍👦🇨🇳#️⃣"
        val text = "$prefix$emoji\r\nGo，Hi!"
        val ink = listOf(InkRange(prefix.length, text.length - 3))
        val doc = Manuscript("a", text, text.length, text.length - 6, ink)
        assertEquals(WritingCounts(12, 6, 8), doc.counts())
        assertEquals(WritingCounts(10, 4, 7), doc.counts(punctuation = false))
        assertEquals(WritingCounts(10, 4, 7), doc.counts(englishWords = true))
        assertEquals(WritingCounts(8, 2, 6), doc.counts(false, true))
        assertEquals(WritingCounts(8, 0, 6), writingCounts(text, ink, false, true))
        doc.select(prefix.length, prefix.length + emoji.length)
        assertEquals(5, doc.counts().selected)
        doc.select(0, 0)
        assertEquals(0, doc.counts().selected)
    }

    @Test fun mixedWordsSpanSeveralBlocksAndSplitAtIgnoredPunctuation() {
        val word = "a".repeat(5000)
        val ink = listOf(InkRange(0, 3), InkRange(word.length - 3, word.length))
        val doc = Manuscript("a", word, 4999, 1, ink)
        assertEquals(WritingCounts(5000, 4998, 6), doc.counts())
        assertEquals(WritingCounts(1, 1, 1), doc.counts(false, true))
        doc.change(2048, 0, ",")
        assertEquals(WritingCounts(2, 0, 2), doc.counts(false, true))
        assertEquals(WritingCounts(3, 0, 2), doc.counts(true, true))
        doc.undo()
        assertEquals(WritingCounts(1, 1, 1), doc.counts(false, true))
        doc.redo()
        assertEquals(WritingCounts(2, 0, 2), doc.counts(false, true))
    }

    @Test fun adoptedInkAndInkOnlyReplayInvalidateTheRightCounts() {
        val doc = Manuscript("a", "甲", 1, 1)
        assertEquals(0, doc.counts().ai)
        doc.adopt(doc.target(), "\n星🌙。")
        assertEquals(WritingCounts(4, 0, 3), doc.counts())
        doc.replace(2, 6, "星🌙。", 6, 2, emptyList())
        assertEquals(WritingCounts(3, 2, 0), doc.counts(false, false))
        doc.undo()
        assertEquals(WritingCounts(3, 0, 2), doc.counts(false, false))
        doc.undo()
        assertEquals(WritingCounts(1, 0, 0), doc.counts())
        doc.redo()
        doc.redo()
        assertEquals(WritingCounts(4, 3, 0), doc.counts())
    }

    @Test fun editingASeamCanExtendAnEarlierGraphemeBeyondTheLookahead() {
        val text = "甲".repeat(1023) + "e" + "乙".repeat(3000)
        val doc = Manuscript("a", text, 1024, 1024, listOf(InkRange(1023, 1024)))
        assertEquals(WritingCounts(4024, 0, 1), doc.counts())
        doc.change(1024, 0, "\u0301".repeat(80))
        assertEquals(WritingCounts(4024, 0, 1), doc.counts())
        doc.change(1023, 81, "👩‍💻")
        assertEquals(WritingCounts(4024, 0, 0), doc.counts())
        doc.undo()
        assertEquals(WritingCounts(4024, 0, 1), doc.counts())
        doc.undo()
        assertEquals(text, doc.snapshot())
    }

    @Test fun longSingleParagraphVersionsRemainReadableAfterLaterEditsAndReplay() {
        for (size in listOf(100_000, 300_000, 1_000_000)) {
            val text = "稿".repeat(size)
            val middle = size / 2
            val doc = Manuscript("a", text, middle, middle, listOf(InkRange(0, size)))
            assertSame(text, doc.snapshot())
            assertEquals(WritingCounts(size, 0, size), doc.counts())
            doc.change(middle, 0, "新")
            val pending = doc.freeze()
            assertEquals(1L, pending.revision)
            doc.select(size + 1, 0)
            assertSame(pending, doc.freeze())
            assertEquals(WritingCounts(size + 1, size + 1, size), doc.counts())
            doc.change(0, 1, "始")
            assertNotSame(pending, doc.freeze())
            assertEquals(text.replaceRange(middle, middle, "新"), pending.snapshot())
            assertSame(pending.snapshot(), pending.snapshot())
            assertSame(doc.snapshot(), doc.freeze().snapshot())
            assertEquals(WritingCounts(size + 1, 0, size - 1), doc.counts())
            doc.undo()
            assertEquals(pending.snapshot(), doc.snapshot())
            assertSame(doc.snapshot(), doc.target().text)
            assertSame(doc.snapshot(), doc.slice(0, doc.length))
            doc.undo()
            assertEquals(text, doc.snapshot())
            assertEquals(WritingCounts(size, 0, size), doc.counts())
        }
    }

    @Test fun aNormalKeystrokeReadsOnlyNeighbouringTextEvenWithoutLineBreaks() {
        val original = "段".repeat(300_000)
        val blocks = TextBlocks(original)
        blocks.counts(0, 0, emptyList(), true, false)
        val changed = original.replaceRange(150_000, 150_000, "字")
        var read = 0
        blocks.changed(150_000, 0, 1, changed.length) { from, to ->
            read += to - from
            changed.substring(from, to)
        }
        assertTrue(read in 1..4096)
        assertEquals(300_001, blocks.counts(0, 0, emptyList(), true, false).total)
        assertEquals(changed, blocks.freeze(1L).snapshot())
    }

    @Test fun localReindexingMatchesACompleteScanAcrossEditsAndReplay() {
        val random = Random(320)
        var expected = "字go，e\u0301 \n".repeat(900)
        val doc = Manuscript("a", expected, 0, 0, listOf(InkRange(0, expected.length)))
        val history = mutableListOf(expected)
        fun verify(text: String, mode: Int) {
            val punctuation = mode and 1 == 0
            val words = mode and 2 == 0
            assertEquals(text, doc.snapshot())
            doc.select(text.length, 0)
            val reference = writingCounts(text, doc.ink, punctuation, words)
            assertEquals(reference.copy(selected = reference.total), doc.counts(punctuation, words))
        }
        repeat(48) { i ->
            val a = random.nextInt(expected.length + 1)
            val b = minOf(expected.length, a + random.nextInt(120))
            val value = "[$i]" + "ed\u0301it、".repeat(random.nextInt(20))
            doc.select(b, a)
            if (i % 3 == 0) doc.adopt(doc.target(), value) else doc.change(a, b - a, value)
            expected = expected.replaceRange(a, b, value)
            history.add(expected)
            verify(expected, i)
        }
        for (i in history.lastIndex downTo 1) {
            doc.undo()
            verify(history[i - 1], i)
        }
        for (i in 1..history.lastIndex) {
            doc.redo()
            verify(history[i], i)
        }
    }
}
