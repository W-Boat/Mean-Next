package io.github.wboat.mean.next.store

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.UUID
import javax.crypto.AEADBadTagException
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class NotebookTest {
    @get:Rule val folder = TemporaryFolder()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private fun notebook() = Notebook(folder.root) { key }
    private fun id() = UUID.randomUUID().toString()

    @Test fun draftsReopenInRecentOrderWithoutChangingTheActiveDraft() {
        val book = notebook()
        assertNull(book.lastId())
        val a = Draft(id(), "\n# 题名\r\n\n  片段 🌱", 3, 1, 10L)
        val b = Draft(id(), "", 0, 0, 20L)
        book.save(a)
        book.setLastId(a.id)
        book.save(b)
        val reopened = notebook()
        assertEquals(a.id, reopened.lastId())
        assertEquals(a, reopened.load(a.id))
        assertEquals(b, reopened.load(b.id))
        assertEquals(listOf(Head(b.id, "未命名", "", 20L), Head(a.id, "题名", "片段 🌱", 10L)), reopened.list())
        reopened.save(a.copy(text = "第二版", updated = 30L))
        assertEquals("第二版", book.list().first().title)
        assertThrows(IllegalArgumentException::class.java) { book.load("../preferences") }
    }

    @Test fun listingReadsOnlyHeadersButSaveAuthenticatesTheWholeOldDraft() {
        val book = notebook()
        val draft = Draft(id(), "密封文稿", 0, 0, 1L)
        book.save(draft)
        val file = File(folder.root, "${draft.id}.draft")
        val damaged = file.readBytes()
        damaged[damaged.lastIndex] = (damaged.last().toInt() xor 1).toByte()
        file.writeBytes(damaged)
        assertEquals(draft.text, notebook().list().single().title)
        assertThrows(Exception::class.java) { book.load(draft.id) }
        assertThrows(Exception::class.java) { book.save(draft.copy(text = "")) }
        assertArrayEquals(damaged, file.readBytes())
    }

    @Test fun settingsArePrivateAndTruncatedFilesCannotBeResetByWritingDefaults() {
        val book = notebook()
        assertEquals(Preferences(), book.preferences())
        val value = Preferences("https://example.org/", "model", "test-only-secret", 20f, 1.4f, true, false, false, false, true)
        book.setPreferences(value)
        assertEquals(value, notebook().preferences())
        assertFalse(value.toString().contains(value.apiKey))
        val file = File(folder.root, "preferences")
        assertFalse(file.readBytes().decodeToString().contains(value.apiKey))
        file.writeBytes(byteArrayOf())
        assertThrows(Exception::class.java) { book.preferences() }
        assertThrows(Exception::class.java) { book.setPreferences(Preferences()) }
        assertEquals(0L, file.length())
    }

    @Test fun indexIsolatesUnreadableDraftsButStrictListingFails() {
        val book = notebook()
        val first = Draft(id(), "甲", 0, 0, 1L)
        val second = Draft(id(), "乙", 0, 0, 2L)
        book.save(first)
        book.save(second)
        val expected = book.list()
        assertEquals(expected to 0, book.index())
        val truncated = File(folder.root, "${id()}.draft")
        truncated.writeBytes(byteArrayOf(0))
        // A copied ciphertext has a valid layout but its tag is bound to a different id.
        File(folder.root, "${first.id}.draft").copyTo(File(folder.root, "${id()}.draft"))
        assertThrows(Exception::class.java) { book.list() }
        val reopened = notebook()
        assertEquals(expected to 2, reopened.index())
        assertEquals(second, reopened.load(second.id))
        assertEquals(first, reopened.load(first.id))
        assertArrayEquals(byteArrayOf(0), truncated.readBytes())
    }

    @Test fun indexPropagatesUnavailableAndMismatchedKeys() {
        val book = notebook()
        val unavailable = Notebook(folder.root) { throw IOException("Key unavailable") }
        assertThrows(IOException::class.java) { unavailable.index() }
        assertEquals(emptyList<Head>() to 0, book.index())
        File(folder.root, "${id()}.draft").writeBytes(byteArrayOf(0))
        assertEquals(emptyList<Head>() to 1, book.index())
        val draft = Draft(id(), "原稿", 0, 0, 1L)
        book.save(draft)
        assertThrows(IOException::class.java) { unavailable.index() }
        val wrongKey = Notebook(folder.root) { KeyGenerator.getInstance("AES").generateKey() }
        assertThrows(AEADBadTagException::class.java) { wrongKey.index() }
        assertEquals(listOf(Head(draft.id, draft.text, "", draft.updated)) to 1, notebook().index())
    }

    @Test fun commitVerificationRejectsStaleTruncatedOrModifiedDestination() {
        val file = folder.newFile()
        val prefix = byteArrayOf(1, 2)
        val body = ByteArray(8193) { it.toByte() }
        file.writeBytes(prefix + body)
        verifyCommit(file, prefix, body)
        assertThrows(IOException::class.java) { verifyCommit(file, byteArrayOf(3, 4), body) }
        assertThrows(IOException::class.java) { verifyCommit(file, prefix, body + 1.toByte()) }
        assertThrows(IOException::class.java) { verifyCommit(file, prefix, body.copyOf(8192)) }
        body[body.lastIndex] = 1
        assertThrows(IOException::class.java) { verifyCommit(file, prefix, body) }
    }
}
