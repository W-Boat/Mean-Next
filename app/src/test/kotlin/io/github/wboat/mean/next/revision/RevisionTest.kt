package io.github.wboat.mean.next.revision

import io.github.wboat.mean.next.text.Manuscript
import io.github.wboat.mean.next.text.TextChange
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class RevisionTest {
    private val every = Picks(true, emptySet())
    private fun String.search(query: String, exact: Boolean = false, scope: Bounds = Bounds(0, length)) =
        Matches.scan(this, Search(query, exact, scope))

    @Test fun caseMultilineAndNativeOffsetsStayAlignedAcrossMixedNewlines() {
        val source = "🙂a\r\nB a\nb A\rb"
        val found = source.search("a\nb")
        assertEquals(listOf(2..5, 7..9, 11..13), found.ranges)
        assertEquals(listOf(7..9), source.search("a\r\nb", true).ranges)
        assertEquals(listOf(7..9), source.search("a\nb", scope = Bounds(3, 13)).ranges)
        assertEquals(0, source.search("\n", scope = Bounds(3, 4)).size)
        assertEquals(0, source.search("\n", scope = Bounds(4, 5)).size)
        assertEquals(1, found.atOrAfter(3))
        assertEquals(2, found.atOrAfter(11))
        assertEquals(0, found.atOrAfter(12))
        assertEquals(listOf(TextChange(2, 6, ""), TextChange(11, 14, "")),
            found.replace(source, "", Picks(true, setOf(1))))
        assertEquals(listOf(TextChange(7, 10, "多\n行")), found.replace(source, "多\n行", Picks(false, setOf(1))))
    }

    @Test fun previewUsesFinalNeighboursAcrossInsertionsAndConsecutiveDeletions() {
        val source = "甲ABC乙"
        val edits = listOf(TextChange(0, 0, "前"), TextChange(1, 2, ""), TextChange(2, 3, ""),
            TextChange(3, 4, "新"), TextChange(5, 5, "后"))
        val plan = Preview(edits, source.length)
        assertEquals("前甲", plan.context(source, 3, true))
        assertEquals("乙后", plan.context(source, 3, false))
        assertEquals("新乙后", plan.context(source, 1, false))
        assertEquals("前甲新乙", plan.context(source, 4, true))
    }

    @Test fun literalNonOverlappingHitsExcludeHalfSurrogatesAndNoOps() {
        val source = "😀😀AaAaA.*.*"
        assertEquals(listOf(0..1, 2..3), source.search("😀").ranges)
        assertEquals(0, source.search("\ud83d").size)
        assertEquals(0, source.search("\ude00").size)
        assertEquals(0, source.search("").size)
        assertEquals(0, source.search("A", scope = Bounds(5, 5)).size)
        assertEquals(listOf(4..5, 6..7), source.search("aa").ranges)
        assertEquals(listOf(9..10, 11..12), source.search(".*").ranges)
        assertEquals(listOf(TextChange(5, 6, "A"), TextChange(7, 8, "A")), source.search("a").replace(source, "A", every))
        assertEquals("😀", source.excerpt(1, 4))
        assertEquals("😀", source.excerpt(0, 3))
    }

    @Test fun resultsSurviveNavigationButNotEditingOrReopeningTheSameId() = runBlocking {
        val cache = RevisionCache()
        val book = Manuscript("doc", "# 标题\n雨雨", 0, 0)
        val document = cache.document(book, book::snapshot)
        val search = Search("雨", true, document.all)
        val hits = document.find(search)
        val outline = document.headings(true)
        book.select(hits.start(1), hits.end(1))
        assertSame(document, cache.document(book) { error("unnecessary snapshot") })
        assertSame(hits, document.find(search))
        assertSame(outline, document.headings(true))
        assertTrue(document.headings(false).isEmpty())
        book.change(0, 1, "晨")
        assertFalse(document.current(book))
        assertNotSame(document, cache.document(book, book::snapshot))
        val reopened = Manuscript("doc", "夕", 0, 0)
        assertFalse(document.current(reopened))
        assertEquals("夕", cache.document(reopened, reopened::snapshot).text)
    }

    @Test fun allHitsAndAllChangesAreAvailableAt100kAnd300k() {
        for (size in listOf(100_000, 300_000)) {
            val source = "雨".repeat(size)
            val matches = source.search("雨")
            assertEquals(size, matches.size)
            assertEquals(size - 1, matches.atOrAfter(size - 1))
            assertEquals(size - 1 until size, matches.ranges.last())
            val picks = Picks(true, setOf(1, size - 2))
            assertEquals(size - 2, picks.count(size))
            val edits = matches.replace(source, "雪", picks)
            assertEquals(size - 2, edits.size)
            assertEquals(TextChange(size - 1, size, "雪"), edits.last())
            val book = Manuscript("long", source, size, 0)
            val plan = Preview(edits, size)
            assertEquals(size == 300_000, plan.needsHistory)
            assertEquals(book.exceedsUndoLimit(edits), plan.needsHistory)
            assertNotNull(book.applyChanges(edits))
            assertEquals("雪雨雪", book.slice(0, 3))
            assertEquals("雪雨雪", book.slice(size - 3, size))
            assertEquals(size == 100_000, book.canUndo)
            if (book.canUndo) {
                book.undo()
                assertEquals(source, book.snapshot())
            }
        }
    }

    @Test fun repeatedPrefixesAndCancellationDoNotNeedASecondFullScan() {
        val text = "a".repeat(300_000) + "b"
        assertEquals(listOf(200_000..300_000), text.search("a".repeat(100_000) + "b").ranges)
        val query = Search("b", true, Bounds(0, text.length))
        var checks = 0
        assertThrows(CancellationException::class.java) {
            Matches.scan(text, query) { if (++checks == 3) throw CancellationException() }
        }
        assertEquals(3, checks)
    }
}
