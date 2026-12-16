package io.github.wboat.mean.next.ui

import io.github.wboat.mean.next.store.Book
import io.github.wboat.mean.next.store.Head
import io.github.wboat.mean.next.store.Place
import io.github.wboat.mean.next.store.Shelf
import io.github.wboat.mean.next.store.Volume
import org.junit.Assert.*
import org.junit.Test

class BooksPageTest {
    private val heads = listOf("c", "x", "a", "old", "trash", "b").map { Head(it, "同名", "", 0L) }
    private val catalog = Shelf(listOf(Book("book", "山", listOf(Volume("v", "春"), Volume("w", "夏")))), mapOf(
        "a" to Place("book", "v", "第一章", 0, favorite = true, bookmark = 7, progress = 2),
        "b" to Place("book", "v", "第二章", 1, favorite = true, archived = true),
        "c" to Place("book", "v", order = 2),
        "x" to Place("book", "w", order = 0),
        "trash" to Place("book", "w", trashed = 100L, favorite = true, archived = true),
    ))

    @Test fun filtersKeepLooseDraftsAndHideArchivedStarsAndDeletedChapters() {
        fun rows(view: ShelfView) = catalog.shelfRows(heads, view, "book", "v")
        assertEquals(listOf("a", "c"), rows(ShelfView.BOOKS).map { it.id })
        assertEquals("第一章", rows(ShelfView.BOOKS).first().title)
        assertEquals(listOf("old"), rows(ShelfView.LOOSE).map { it.id })
        assertEquals(listOf("a"), rows(ShelfView.STAR).map { it.id })
        assertEquals(listOf("b"), rows(ShelfView.ARCHIVE).map { it.id })
        assertEquals(listOf("trash"), catalog.trashRows(heads).map { it.id })
    }

    @Test fun reorderKeepsHiddenSlotsAndRejectsOutdatedAndCrossVolumeMoves() {
        val reordered = catalog.orderChapters(heads, listOf("a", "c"), 0, 1)
        assertEquals(listOf("c", "b", "a", "x"), reordered.chapters("book", heads).map { it.id })
        assertEquals(catalog.place("a").copy(order = 2), reordered.place("a"))
        assertEquals(catalog, reordered.orderChapters(heads, listOf("c", "a"), 1, 0))
        assertSame(catalog, catalog.orderChapters(heads, listOf("c", "a"), 0, 1))
        assertSame(catalog, catalog.orderChapters(heads, listOf("a", "x"), 0, 1))
    }

    @Test fun batchMoveAppendsInDisplayOrderPreservingReadingPositionAndTitle() {
        val next = catalog.moveChapters(heads, listOf("old", "a", "old", "trash", "missing"), "book", "w")
        assertEquals(listOf("x", "old", "a"), next.shelfRows(heads, ShelfView.BOOKS, "book", "w").map { it.id })
        assertEquals(catalog.place("a").copy(volume = "w", order = 2), next.place("a"))
        assertEquals(catalog.place("trash"), next.place("trash"))
        assertFalse("missing" in next.places)
        assertSame(catalog, catalog.moveChapters(heads, listOf("old"), "book", "gone"))
        val loose = next.moveChapters(heads, listOf("a"), "", "")
        assertEquals("第一章", loose.shelfRows(heads, ShelfView.LOOSE, "", "").single().title)
    }

    @Test fun retentionIsAdvisoryAndRestorePreservesOriginalLocationAndFlags() {
        val time = 100L + 30L * 86_400_000L
        assertFalse(catalog.dueForRemoval("trash", time - 1))
        assertTrue(catalog.dueForRemoval("trash", time))
        assertFalse(catalog.dueForRemoval("old", time))
        assertFalse(catalog.dueForRemoval("trash", 10L))
        assertFalse(catalog.copy(retention = 90).dueForRemoval("trash", time))
        val restored = catalog.restorePlaces(setOf("trash", "old", "missing"))
        assertEquals(catalog.place("trash").copy(trashed = 0L), restored.place("trash"))
        assertEquals(catalog.places.keys, restored.places.keys)
        val noVolume = catalog.copy(books = listOf(Book("book", "山"))).restorePlaces(listOf("trash"))
        assertEquals("book", noVolume.place("trash").book)
        assertEquals("", noVolume.place("trash").volume)
        val loose = catalog.copy(books = emptyList()).restorePlaces(listOf("trash"))
        assertEquals("未分组", loose.location(loose.place("trash")))
        assertEquals("", loose.place("trash").book)
    }
}
