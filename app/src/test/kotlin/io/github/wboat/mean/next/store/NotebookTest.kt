package io.github.wboat.mean.next.store

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.UUID
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class NotebookTest {
    @get:Rule val folder = TemporaryFolder()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private fun notebook() = Notebook(folder.root) { key }
    private fun id() = UUID.randomUUID().toString()

    // Encode fixtures independently of the current writer using the original 0.1 contract.
    private fun legacy(name: String, bytes: ByteArray, header: ByteArray? = null): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD("notebook/1/$name".encodeToByteArray())
        if (header != null) cipher.updateAAD(header)
        return cipher.iv + cipher.doFinal(bytes)
    }

    @Test fun opensOriginalPreferencesAndDraftWithoutRewritingEither() {
        val raw = """{"endpoint":"https://example.org/","model":"model","apiKey":"old-key","size":20,"spacing":1.4,
            "dark":true,"breathe":false,"motion":false,"serif":false,"offline":true}"""
        val preferences = legacy("preferences", raw.encodeToByteArray())
        val settings = File(folder.root, "preferences").apply { writeBytes(preferences) }
        val draft = Draft(id(), "旧稿\n正文", 4, 1, 12L)
        val bytes = draft.text.encodeToByteArray()
        val metadata = JSONObject().put("title", "旧稿").put("preview", "正文")
            .put("updated", 12L).put("start", 4).put("end", 1).put("bytes", bytes.size)
        val header = legacy("${draft.id}.head", metadata.toString().encodeToByteArray())
        val record = ByteBuffer.allocate(4).putInt(header.size).array() + header + legacy("${draft.id}.text", bytes, header)
        val file = File(folder.root, "${draft.id}.draft").apply { writeBytes(record) }
        val book = notebook()
        assertEquals(Preferences("https://example.org/", "model", "old-key", 20f, 1.4f, true, false, false, false, true),
            book.preferences())
        assertEquals(draft, book.load(draft.id))
        book.savePosition(draft.id, 12L, 1, 2, 3, 7)
        assertEquals(draft.copy(start = 1, end = 2, first = 3, offset = 7), notebook().load(draft.id))
        assertArrayEquals(preferences, settings.readBytes())
        assertArrayEquals(record, file.readBytes())
    }

    @Test fun preferencesRoundTripAndValidateBeforeReplacingSavedConsent() {
        val saved = Preferences(warm = true, gap = 8, strip = false, literalAt = true, mode = 0, pause = 15,
            automatic = true, learning = true, person = "同桌", description = "偏好短句", useMemory = true)
        val book = notebook()
        book.setPreferences(saved)
        assertFalse(File(folder.root, "preferences").readBytes().decodeToString().contains(saved.description))
        for (invalid in listOf(saved.copy(mode = -1), saved.copy(mode = 3), saved.copy(pause = 5), saved.copy(gap = 3),
                saved.copy(person = " "), saved.copy(person = "名".repeat(33)), saved.copy(description = "文".repeat(501)))) {
            assertThrows(IllegalArgumentException::class.java) { book.setPreferences(invalid) }
        }
        assertEquals(saved, notebook().preferences())
        val changed = saved.copy(mode = 2, pause = 8, automatic = false, learning = false)
        book.setPreferences(changed)
        assertEquals(changed, notebook().preferences())
    }

    @Test fun independentSettingsCannotBeReadAcrossNamesOrOverwrittenAfterDamage() {
        val book = notebook()
        assertNull(book.loadMind())
        assertTrue(book.privatePapers().isEmpty())
        val ids = setOf(id(), id())
        val mind = """{"memory":"只提问，不续写"}"""
        book.setPrivatePapers(ids)
        book.saveMind(mind)
        assertThrows(IllegalArgumentException::class.java) { book.setPrivatePapers(setOf("../mind")) }
        assertThrows(Exception::class.java) { book.saveMind("not json") }
        assertEquals(ids, notebook().privatePapers())
        assertEquals(mind, notebook().loadMind())
        val personal = File(folder.root, "private")
        val learning = File(folder.root, "mind")
        val privateBytes = personal.readBytes()
        assertFalse(privateBytes.decodeToString().contains(ids.first()))
        assertFalse(learning.readBytes().decodeToString().contains("只提问"))
        learning.writeBytes(privateBytes)
        assertThrows(AEADBadTagException::class.java) { book.saveMind("{}") }
        assertArrayEquals(privateBytes, learning.readBytes())
        assertEquals(ids, book.privatePapers())
        personal.writeBytes(byteArrayOf(1))
        assertThrows(IOException::class.java) { book.privatePapers() }
        assertThrows(IOException::class.java) { book.setPrivatePapers(emptySet()) }
        assertArrayEquals(byteArrayOf(1), personal.readBytes())
    }

    @Test fun positionChangesLeaveLongTextAndOrderUntouchedAndCannotCrossRevisions() {
        val book = notebook()
        val draft = Draft(id(), "长".repeat(100_000), 0, 1, 19L, 500, 8)
        book.save(draft)
        val file = File(folder.root, "${draft.id}.draft")
        val original = file.readBytes()
        val moved = draft.copy(start = 10, end = 2, first = 98_000, offset = -5)
        book.savePosition(draft.id, 19L, 10, 2, 98_000, -5)
        book.savePosition(draft.id, 18L, 0, 0, 0, 0)
        assertThrows(IllegalArgumentException::class.java) { book.savePosition(draft.id, 19L, 0, 0, 100_001, 0) }
        assertEquals(moved, notebook().load(draft.id))
        assertEquals(19L, book.list().single().updated)
        assertArrayEquals(original, file.readBytes())
        val newText = draft.copy(text = draft.text + "！", first = 40)
        book.save(newText)
        assertEquals(newText, notebook().load(draft.id))
        assertTrue(book.versions(draft.id).isEmpty())
    }

    @Test fun swappedPositionFallsBackToAuthenticatedDraftAndCannotBeOverwritten() {
        val book = notebook()
        val a = Draft(id(), "第一稿", 3, 2, 7, 1, 2)
        val b = a.copy(id = id())
        book.save(a)
        book.save(b)
        book.savePosition(a.id, 7, 1, 1, 2, 10)
        val wrong = File(folder.root, "${a.id}.position").readBytes()
        val file = File(folder.root, "${b.id}.position").apply { writeBytes(wrong) }
        assertEquals(b, notebook().load(b.id))
        assertThrows(AEADBadTagException::class.java) { book.savePosition(b.id, 7, 0, 0, 0, 0) }
        val fresh = b.copy(text = "第一稿续", updated = 8)
        book.save(fresh)
        assertEquals(fresh, notebook().load(b.id))
        assertArrayEquals(wrong, file.readBytes())
    }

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
