package io.github.wboat.mean.next.backup

import io.github.wboat.mean.next.store.*
import io.github.wboat.mean.next.text.InkRange
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.util.UUID
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class BackupTest {
    @get:Rule val folder = TemporaryFolder()
    private val pass = "一把钥匙🌱共十字".toCharArray()
    private fun id() = UUID.randomUUID().toString()
    private fun db(): Notebook {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        return Notebook(folder.newFolder()) { key }
    }
    private fun Notebook.encode(extras: Boolean = true) = ByteArrayOutputStream().also { backup(it, pass, extras, extras) }.toByteArray()

    @Test fun selectedRestoreAcrossDevicesRemapsAllReferencesAndKeepsTheOldCopy() {
        val from = db(); val to = db()
        val d = Draft(id(), "甲🌱乙\r\n" + "正文".repeat(25000), 4, 1, 200, 1, -17, listOf(InkRange(1, 3)), 1)
        val other = Draft(id(), "略", 1, 1, 100)
        from.save(d); from.save(other)
        val before = d.copy(text = "甲🌱乙", updated = 90)
        from.protect(before, "整理前")
        val v = Volume(id(), "第一卷")
        val b = Book(id(), "雨夜", listOf(v), listOf(Note(id(), "人物", "林晚", d.id), Note(id(), "地点", "车站", other.id)), lastRead = d.id)
        val place = Place(b.id, v.id, "重逢", 7, favorite = true, trashed = 321, bookmark = 1, progress = 3)
        from.saveShelf(Shelf(listOf(b), mapOf(d.id to place)))
        from.setPreferences(Preferences(apiKey = "sk-secret-test", model = "private-model", endpoint = "https://private-server/",
            person = "私密人格", description = "hidden biography", warm = true, comma = 2, size = 21f, toolRows = 2))
        to.save(d); to.saveShelf(Shelf(listOf(b), mapOf(d.id to place))); to.setLastId(d.id)
        val bytes = from.encode()
        assertFalse(bytes.decodeToString().contains("重逢"))
        val raw = unseal(bytes.inputStream(), pass).readBytes().decodeToString()
        for (forbidden in listOf("sk-secret-test", "private-model", "private-server", "私密人格", "hidden biography")) assertFalse(raw.contains(forbidden))
        val cache = folder.newFolder()
        Backup.inspect(cache, bytes.inputStream(), pass).use { backup ->
            assertEquals(2, backup.items.size)
            assertEquals("重逢", backup.items.single { it.id == d.id }.title)
            assertEquals(1, backup.items.sumOf { it.versions })
            assertTrue(cache.listFiles()!!.isEmpty())
            bytes.fill(0)
            val restored = backup.restore(to, setOf(d.id), true, true)
            val new = restored.copies.getValue(d.id)
            assertEquals(0, restored.skipped)
            assertEquals(Preferences(warm = true, comma = 2, size = 21f, toolRows = 2), restored.settings)
            assertEquals(setOf(new), to.privatePapers()); assertNotEquals(d.id, new)
            assertEquals(setOf(new, d.id), to.list().map { it.id }.toSet())
            assertEquals(d, to.load(d.id)); assertEquals(d.id, to.lastId())
            assertEquals(d.copy(id = new), to.load(new))
            val version = to.versions(new).single()
            assertEquals("整理前", version.reason); assertEquals(from.versions(d.id).single().time, version.time)
            assertEquals(before.copy(id = new), to.readVersion(new, version.key))
            val shelf = to.shelf(); val copy = shelf.books.last()
            assertEquals(b, shelf.books.first()); assertNotEquals(b.id, copy.id)
            assertEquals(new, copy.lastRead); assertEquals(listOf(new, ""), copy.notes.map { it.source })
            assertEquals(place.copy(book = copy.id, volume = copy.volumes.single().id, archived = true, trashed = 0), shelf.place(new))
        }
    }

    @Test fun unsignedTailDamageAndWrongPasswordCannotReachWrites() {
        val original = db(); val target = db(); val cache = folder.newFolder()
        val d = Draft(id(), "很长的文字".repeat(7000), 0, 0, 5)
        original.save(d); target.save(d); target.setPrivatePapers(setOf(d.id))
        val bytes = original.encode(false)
        fun reject(data: ByteArray, password: CharArray = pass) {
            assertThrows(Exception::class.java) {
                Backup.inspect(cache, data.inputStream(), password).use { it.restore(target, setOf(d.id), false, false) }
            }
            assertEquals(listOf(d.id), target.list().map { it.id }); assertEquals(d, target.load(d.id))
            assertEquals(setOf(d.id), target.privatePapers()); assertEquals(Shelf(), target.shelf())
            assertTrue(cache.listFiles()!!.isEmpty())
        }
        reject(bytes, "another password".toCharArray())
        reject(bytes.copyOf(bytes.size - 20))
        reject(bytes + byteArrayOf(1))
        reject(bytes.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() })
        reject(bytes.copyOf().also { it.fill(127, 36, 40) })
        Backup.inspect(cache, bytes.inputStream(), pass).use {
            assertFalse(it.hasSettings); assertEquals(0, it.items.single().versions)
            assertThrows(IllegalArgumentException::class.java) { it.restore(target, setOf(id()), true, true) }
        }
    }
}
