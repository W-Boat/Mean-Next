package io.github.wboat.mean.next.ui

import io.github.wboat.mean.next.markup.*
import io.github.wboat.mean.next.revision.Bounds
import io.github.wboat.mean.next.revision.Matches
import io.github.wboat.mean.next.revision.Search
import io.github.wboat.mean.next.store.Book
import io.github.wboat.mean.next.store.Head
import io.github.wboat.mean.next.store.Place
import io.github.wboat.mean.next.store.Shelf
import io.github.wboat.mean.next.store.Volume
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class ReadSearchTest {
    private val a = Head("a", "雨", "", 7L)
    private val b = Head("b", "雪", "", 8L)
    private val c = Head("c", "春", "", 9L)
    private val d = Head("d", "花", "", 10L)
    private val heads = listOf(a, b, c, d)
    private val shelf = Shelf(books = listOf(Book("one", "季节", listOf(Volume("v", "初冬")), lastRead = "b")),
        places = mapOf("a" to Place("one", "v", order = 1), "b" to Place("one", "v", archived = true, progress = 421, bookmark = 38),
            "c" to Place("one", "v", trashed = 100L)), readTheme = 2, readSize = 21)

    @Test fun searchExcludesPrivateAndTrashBeforeReadingAndKeepsArchives() {
        fun visible(area: SearchArea, hidden: Set<String> = setOf("a"), book: String = "one") =
            heads.filter { searchable(it, shelf, hidden, area, book, "a") }
        assertEquals(listOf(b, d), visible(SearchArea.ALL))
        assertEquals(listOf(b), visible(SearchArea.BOOK))
        assertTrue(visible(SearchArea.CURRENT).isEmpty())
        assertEquals(listOf(a), visible(SearchArea.CURRENT, emptySet()))
        assertTrue(visible(SearchArea.BOOK, book = "").isEmpty())
        assertEquals(listOf(a, b), visible(SearchArea.BOOK, emptySet()))
    }

    @Test fun windowBoundariesKeepOriginalCrLfAndSurrogatePositions() {
        val query = "🌱甲\nB"
        for (width in 32762..32770) {
            val text = "文".repeat(width) + "🌱甲\r\nb🌱甲\rB"
            val all = Matches.scan(text, Search(query, false, Bounds(0, text.length)))
            for (i in 0 until all.size) {
                val hit = requireNotNull(bodyHit(a, text, query, i))
                assertEquals(2, hit.count)
                assertEquals(all.start(i), hit.start)
                assertEquals(all.end(i), hit.end)
                assertFalse(hit.before.firstOrNull()?.isLowSurrogate() == true)
                assertFalse(hit.after.lastOrNull()?.isHighSurrogate() == true)
            }
        }
        assertNull(bodyHit(b, "🌱", "\uD83C"))
    }

    @Test fun denseMatchesHaveBoundedPreviewsAndCancellationInterruptsTheScan() {
        val text = "雨".repeat(300001)
        val last = requireNotNull(bodyHit(a, text, "雨雨雨", 99999))
        assertEquals(100000, last.count)
        assertEquals(299997, last.start)
        assertTrue(last.before.length <= 25)
        assertEquals("雨", last.after)
        assertNull(bodyHit(a, text, "雨雨雨", 100000))
        var checks = 0
        try {
            bodyHit(a, text, "未命中") { if (++checks == 4) throw CancellationException() }
            fail("scan did not cancel")
        } catch (_: CancellationException) { assertEquals(4, checks) }
        val newer = requireNotNull(bodyHit(b, "雨", "雨"))
        assertEquals(listOf(last, newer), orderedHits(listOf(newer, last), false))
        assertEquals(listOf(newer, last), orderedHits(listOf(last, newer), true))
    }

    @Test fun bookProgressAndBookmarkSurviveSortingAndDeletingTheLastChapter() {
        val restored = Shelf.decode(shelf.encode())
        val list = restored.chapters("one", heads)
        assertEquals(listOf(b, a), list)
        assertEquals(ReadAnchor(0, 421), readingStart(restored, "one", list, "a"))
        assertEquals(ReadAnchor(0, 0), readingStart(restored, "one", listOf(a), "a"))
        assertEquals(38, restored.place("b").bookmark)
        assertEquals(21, restored.readSize); assertEquals(2, restored.readTheme)
    }

    @Test fun tappingFoldedTextAndRestoringLateInALongChapterUseSourceOffsets() {
        val text = "甲".repeat(300000) + "\n**雨🌱**"
        val blocks = readingIndex(text, true)
        val block = blocks[blocks.indexAt(300004)]
        val row = readingText(text.substring(block.start, block.end), block.start, block.kind, emptyList())
        assertEquals("雨🌱", row.text)
        assertEquals(300003, row.sourceAt(0))
        assertEquals(300004, row.sourceAt(row.displayAt(300004)))
        assertEquals(300004, row.sourceAt(2))
    }
}
