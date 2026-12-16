package io.github.wboat.mean.next.works

import io.github.wboat.mean.next.store.Book
import io.github.wboat.mean.next.store.Head
import io.github.wboat.mean.next.store.Note
import io.github.wboat.mean.next.store.Place
import io.github.wboat.mean.next.store.Shelf
import org.junit.Assert.*
import org.junit.Test

class WorkSourcesTest {
    private val book = Book("a", "雨", notes = listOf(
        Note("1", "人物", "林晚"), Note("2", CANDIDATE, "她在等车。", "now"),
        Note("3", "地点", "故乡", "private"), Note("4", "写作风格", "另一本", "moved"),
        Note("5", "章节摘要", "到站。", "next"), Note("6", "伏笔", "已删", "trash"),
        Note("7", "人物", "已清空", "missing")))
    private val shelf = Shelf(listOf(book, Book("b", "同名人物")), mapOf(
        "old" to Place("a", order = 0), "private" to Place("a", order = 1),
        "now" to Place("a", order = 2), "moved" to Place("b", order = 3),
        "trash" to Place("a", order = 4, trashed = 2L), "next" to Place("a", order = 5)))
    private val hidden = setOf("private")
    private val heads = shelf.places.keys.reversed().map { Head(it, it, "", 0L) }
    private val sources = WorkSources(shelf, book, heads, hidden)

    @Test fun onlyAnExplicitOnlineManualQuestionMayAttach() {
        for (flags in 0..31) {
            val allowed = allowsWorkContext(flags and 1 != 0, flags and 2 != 0,
                flags and 4 != 0, flags and 8 != 0, flags and 16 != 0)
            assertEquals(flags == 3, allowed)
        }
    }

    @Test fun resolveByCurrentManuscriptAndHidePrivateOrMissingSources() {
        assertEquals(book, shelf.ownerOf("now", hidden))
        assertEquals("b", shelf.ownerOf("moved", hidden)?.id)
        listOf("private", "trash", "missing").forEach { assertNull(shelf.ownerOf(it, hidden)) }
        assertEquals(listOf("1", "2", "5"), sources.notes.map { it.id })
        assertEquals(listOf("1", "5"), sources.confirmed.map { it.id })
        assertEquals(listOf("next"), sources.neighbours("now").map { it.id })
        assertTrue(sources.neighbours("private").isEmpty())
        assertTrue(sources.neighbours("moved").isEmpty())
    }

    @Test fun confirmationSurvivesPersistenceAndMovingTheSourceRevokesAccess() {
        val accepted = book.copy(notes = book.notes.map { if (it.kind == CANDIDATE) it.copy(kind = "章节摘要") else it })
        val saved = Shelf.decode(shelf.copy(books = listOf(accepted)).encode())
        val first = WorkSources(saved, saved.books.first(), heads, hidden)
        assertTrue(first.confirmed.any { it.id == "2" })
        val moved = saved.copy(places = saved.places + ("now" to Place("b")))
        assertFalse(WorkSources(moved, accepted, heads, hidden).confirmed.any { it.id == "2" })
    }

    @Test fun relatedPassagesNeverReadBlockedChaptersAndNeverExposeAdjacentParagraphs() {
        val read = mutableListOf<String>()
        val result = sources.matches("林晚") { id ->
            read.add(id)
            "引子\r\n林晚在等车。\n下一段"
        }
        assertEquals(listOf("old", "now", "next"), read)
        assertEquals(3, result.size)
        assertTrue(result.all { it.text == "林晚在等车。" })
        assertTrue(sources.matches("  ") { error("empty query must not read") }.isEmpty())
    }

    @Test fun excerptsUseExactBoundariesAndCanReturnToTheOriginalSentence() {
        val text = "下雨了。她说：“等等！”\r\n他停下了。\n末班车开走了。"
        val at = text.indexOf('\r')
        assertEquals("她说：“等等！”", passageAt(text, at, true))
        assertEquals("下雨了。她说：“等等！”", passageAt(text, at, false))
        assertEquals("他停下了。", passageAt(text, text.indexOf('停'), true))
        val digest = chapterDigest(text)
        assertTrue(digest.startsWith("下雨了。"))
        assertTrue(digest.endsWith("末班车开走了。"))
        assertEquals(0..3, sourceRange(text, digest))
        assertNull(sourceRange("已改稿", digest))
        assertEquals("", chapterDigest(" \r\n"))
    }

    @Test fun displayedPayloadIncludesHeadingAndNeverCutsAnEmoji() {
        val preview = WorkExcerpt("本章", "雨".repeat(4090) + "🌱未附带").render()
        assertEquals("【本章】\n" + "雨".repeat(4090), preview)
        assertTrue(preview.length <= CONTEXT_LIMIT)
        assertEquals(3, tokenEstimate("雨🌱rain"))
    }
}
