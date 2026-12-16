package io.github.wboat.mean.next.store

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class ShelfTest {
    @get:Rule val folder = TemporaryFolder()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private fun db() = Notebook(folder.root) { key }
    private val draft = Draft(UUID.randomUUID().toString(), "窗台上的薄荷。", 1, 2, 5)

    @Test fun legacyDraftSurvivesFilingAndAChangedCatalogCannotBeSilentlyReplaced() {
        val db = db()
        db.save(draft)
        assertEquals(Shelf(), db.shelf())
        val bytes = folder.root.resolve("${draft.id}.draft").readBytes()
        val shelf = Shelf(listOf(Book("a", "雾中来信")), mapOf(draft.id to Place("a", title = "灯塔")))
        db.saveShelf(shelf)
        assertEquals(shelf, db().shelf())
        assertArrayEquals(bytes, folder.root.resolve("${draft.id}.draft").readBytes())
        assertThrows(IllegalArgumentException::class.java) { db.saveShelf(shelf.copy(books = emptyList())) }
        val f = folder.root.resolve("shelf-v1")
        val data = f.readBytes()
        assertFalse(data.decodeToString().contains("雾中来信"))
        data[data.lastIndex] = (data.last().toInt() xor 1).toByte()
        f.writeBytes(data)
        assertThrows(Exception::class.java) { db.saveShelf(Shelf()) }
        assertArrayEquals(data, f.readBytes())
        assertEquals(draft, db.load(draft.id))
    }

    @Test fun onlyTrashedDraftCanLoseItsBodyHistoryAndLastPosition() {
        val db = db()
        db.save(draft); db.setLastId(draft.id); db.protect(draft, "清空前")
        assertThrows(IllegalArgumentException::class.java) { db.purge(draft.id) }
        assertEquals(1, db.versions(draft.id).size)
        db.saveShelf(Shelf(places = mapOf(draft.id to Place(trashed = 99L))))
        db.purge(draft.id)
        assertNull(db.lastId())
        assertTrue(db.versions(draft.id).isEmpty()); assertTrue(db.list().isEmpty())
    }
}
