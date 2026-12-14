package io.github.wboat.mean.next.store

import io.github.wboat.mean.next.text.InkRange
import org.json.JSONException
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

    private fun record(name: String, metadata: JSONObject, payload: ByteArray): ByteArray {
        val header = legacy("$name.head", metadata.put("bytes", payload.size).toString().encodeToByteArray())
        return ByteBuffer.allocate(4).putInt(header.size).array() + header + legacy("$name.text", payload, header)
    }

    @Test fun opensOriginalPreferencesAndDraftWithoutRewritingEither() {
        val raw = """{"endpoint":"https://example.org/","model":"model","apiKey":"old-key","size":20,"spacing":1.4,
            "dark":true,"breathe":false,"motion":false,"serif":false,"offline":true}"""
        val preferences = legacy("preferences", raw.encodeToByteArray())
        val settings = File(folder.root, "preferences").apply { writeBytes(preferences) }
        val draft = Draft(id(), "旧稿\n正文", 4, 1, 12L)
        val bytes = draft.text.encodeToByteArray()
        val metadata = JSONObject().put("title", "旧稿").put("preview", "正文")
            .put("updated", 12L).put("start", 4).put("end", 1)
        val record = record(draft.id, metadata, bytes)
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

    @Test fun opens030DraftAndSnapshotWithPositionsAndCanAddInkWithoutRewritingHistory() {
        val draft = Draft(id(), "旧稿\n🌱文字", 6, 3, 17L, 3, -7)
        val metadata = JSONObject().put("title", "旧稿").put("preview", "🌱文字").put("updated", 17L)
            .put("start", 6).put("end", 3).put("first", 3).put("offset", -7).put("length", draft.text.length)
        val text = draft.text.encodeToByteArray()
        val original = record(draft.id, metadata, text)
        val file = File(folder.root, "${draft.id}.draft").apply { writeBytes(original) }
        val snapshot = Snapshot(folder.newFolder("history"), draft.id, id())
        val history = record(snapshot.name, metadata.put("reason", "手动保存").put("time", 18L), text)
        snapshot.file.writeBytes(history)
        val book = notebook()
        assertEquals(draft, book.load(draft.id))
        assertArrayEquals(original, file.readBytes())
        val marked = draft.copy(ink = listOf(InkRange(3, 5)), updated = 19L)
        book.save(marked)
        assertEquals(marked, notebook().load(draft.id))
        assertEquals(draft, notebook().readVersion(draft.id, book.versions(draft.id).single().key))
        assertArrayEquals(history, snapshot.file.readBytes())
    }

    @Test fun inheritedFormatKeeps031InkAndSelectionWithoutRewritingTheHeader() {
        val original = Draft(id(), "甲🌱乙", 4, 1, 12L, 1, -2, listOf(InkRange(1, 3)))
        val metadata = JSONObject().put("title", original.text).put("preview", "").put("length", original.text.length)
            .put("updated", 12L).put("start", 4).put("end", 1).put("first", 1).put("offset", -2)
        val body = ByteBuffer.allocate(13).put(-1).putInt(1).putInt(1).putInt(3).array() + original.text.encodeToByteArray()
        val bytes = record(original.id, metadata, body)
        val file = File(folder.root, "${original.id}.draft").apply { writeBytes(bytes) }
        val read = notebook().load(original.id)
        assertEquals(-1, read.format)
        assertEquals(original, read)
        notebook().checkpoint(read)
        assertArrayEquals(bytes, file.readBytes())
        val version = notebook().versions(original.id).single()
        assertEquals(original, notebook().readVersion(original.id, version.key))
    }

    @Test fun formatLivesInTheAuthenticatedHeaderAndSurvivesCursorUpdates() {
        val book = notebook()
        val plain = Draft(id(), "# 原样", 1, 2, 11L, format = 0)
        book.save(plain)
        val file = File(folder.root, "${plain.id}.draft")
        val old = file.readBytes()
        book.savePosition(plain.id, plain.updated, 2, 3, 1, -2)
        assertEquals(plain.copy(start = 2, end = 3, first = 1, offset = -2), notebook().load(plain.id))
        val markdown = plain.copy(format = 1)
        book.save(markdown)
        assertEquals(markdown, notebook().load(plain.id))
        val fresh = file.readBytes()
        for (format in listOf(-2, 2)) {
            val invalid = markdown.copy(format = format)
            assertThrows(IllegalArgumentException::class.java) { book.save(invalid) }
            assertThrows(IllegalArgumentException::class.java) { book.checkpoint(invalid) }
        }
        assertArrayEquals(fresh, file.readBytes())
        val mixed = old.copyOfRange(0, 4 + ByteBuffer.wrap(old).int) +
            fresh.copyOfRange(4 + ByteBuffer.wrap(fresh).int, fresh.size)
        file.writeBytes(mixed)
        assertThrows(AEADBadTagException::class.java) { book.load(plain.id) }
        assertThrows(AEADBadTagException::class.java) { book.save(plain) }
        assertArrayEquals(mixed, file.readBytes())
    }

    @Test fun unknownAuthenticatedFormatCannotBeOverwrittenAsAnInheritedDraft() {
        val original = Draft(id(), "旧稿", 0, 2, 8L)
        val metadata = JSONObject().put("title", "旧稿").put("preview", "").put("updated", 8L)
            .put("start", 0).put("end", 2).put("format", 3)
        val bytes = record(original.id, metadata, original.text.encodeToByteArray())
        val file = File(folder.root, "${original.id}.draft").apply { writeBytes(bytes) }
        assertThrows(IOException::class.java) { notebook().load(original.id) }
        assertThrows(IOException::class.java) { notebook().save(original) }
        assertArrayEquals(bytes, file.readBytes())
    }

    @Test fun legacyStripMigratesOnlyWhenTheUserSavesPreferences() {
        val file = File(folder.root, "preferences")
        val raw = JSONObject("""{"endpoint":"https://example.org/","model":"m","apiKey":"old-key",
            "size":18,"spacing":1.75,"dark":false,"breathe":true,"motion":true,"serif":true,"offline":false}""")
        for (strip in listOf(false, true)) {
            val bytes = legacy("preferences", raw.put("strip", strip).toString().encodeToByteArray())
            file.writeBytes(bytes)
            val prefs = notebook().preferences()
            assertEquals(Preferences(endpoint = "https://example.org/", model = "m", apiKey = "old-key", strip = strip), prefs)
            assertEquals(if (strip) 1 else 0, prefs.toolRows)
            assertTrue(prefs.pairs && prefs.erasePairs && prefs.exitQuotes && prefs.shortcuts && prefs.count)
            assertEquals(1, prefs.indent)
            assertFalse(prefs.automatic || prefs.useMemory || prefs.learning || prefs.markAi)
            assertArrayEquals(bytes, file.readBytes())
            notebook().setPreferences(prefs)
            assertEquals(prefs, notebook().preferences())
        }
        val bytes = legacy("preferences", raw.put("size", 12).toString().encodeToByteArray())
        file.writeBytes(bytes)
        val legacySize = notebook().preferences()
        assertEquals(14f, legacySize.size, 0f)
        assertEquals("old-key", legacySize.apiKey)
        assertArrayEquals(bytes, file.readBytes())
    }

    @Test fun writingPreferencesRoundTripAndRejectInvalidRangesWithoutReplacingSettings() {
        val value = Preferences(size = 30f, gap = 16, pairs = false, erasePairs = false, exitQuotes = false,
            indent = 2, autoList = true, comma = 2, blankLine = true, tapEnd = true, rules = 2, ruleAlpha = 100,
            ruleShift = -8, spaces = true, markAi = true, centered = true, smooth = true, elastic = true,
            focus = 2, margin = 28, toolRows = 2, shortcuts = false, count = false, punctuation = false,
            englishWords = true, copyGap = true, copyTrim = true, exportGap = true, exportTrim = true)
        val book = notebook()
        book.setPreferences(value)
        assertEquals(value, notebook().preferences())
        for (invalid in listOf(value.copy(size = 13f), value.copy(size = 31f), value.copy(indent = -1),
                value.copy(comma = 3), value.copy(rules = -1), value.copy(ruleAlpha = 101), value.copy(ruleShift = -9),
                value.copy(margin = 20), value.copy(focus = 3), value.copy(toolRows = 3))) {
            assertThrows(IllegalArgumentException::class.java) { book.setPreferences(invalid) }
        }
        assertEquals(value, notebook().preferences())
        val minimal = value.copy(size = 14f, ruleAlpha = 0, ruleShift = 8, margin = 16, toolRows = 0, strip = false)
        book.setPreferences(minimal)
        assertEquals(minimal, notebook().preferences())
    }

    @Test fun preferencesRoundTripAndValidateBeforeReplacingSavedConsent() {
        val saved = Preferences(warm = true, gap = 8, strip = false, literalAt = true, mode = 0, pause = 15,
            automatic = true, learning = true, person = "同桌", description = "偏好短句", useMemory = true,
            markdown = false, literalHash = true, chatDelay = 8, toolbar = "[\"" + "文".repeat(63_996) + "\"]")
        val book = notebook()
        book.setPreferences(saved)
        val encrypted = File(folder.root, "preferences").readBytes().decodeToString()
        assertFalse(encrypted.contains(saved.description))
        assertFalse(encrypted.contains("文".repeat(8)))
        for (invalid in listOf(saved.copy(mode = -1), saved.copy(mode = 3), saved.copy(pause = 5), saved.copy(gap = 3),
                saved.copy(toolbar = saved.toolbar + " "), saved.copy(chatDelay = 4),
                saved.copy(person = " "), saved.copy(person = "名".repeat(33)), saved.copy(description = "文".repeat(501)))) {
            assertThrows(IllegalArgumentException::class.java) { book.setPreferences(invalid) }
        }
        assertEquals(saved, notebook().preferences())
        val changed = saved.copy(mode = 2, pause = 8, automatic = false, learning = false, chatDelay = 15)
        book.setPreferences(changed)
        assertEquals(changed, notebook().preferences())
    }

    @Test fun malformedNewPreferencesCannotBeReplacedByDefaults() {
        val metadata = JSONObject("""{"endpoint":"https://example.org/","model":"model","apiKey":"old-key",
            "size":20,"spacing":1.4,"dark":true,"breathe":false,"motion":false,"serif":false,"offline":true}""")
        val file = File(folder.root, "preferences")
        for ((name, value) in mapOf("markdown" to "true", "literalHash" to 1, "toolbar" to false, "chatDelay" to "8",
                "pairs" to 1, "toolRows" to "1", "ruleAlpha" to false, "englishWords" to "true", "exportTrim" to 0)) {
            val bytes = legacy("preferences", metadata.put(name, value).toString().encodeToByteArray())
            file.writeBytes(bytes)
            assertThrows(JSONException::class.java) { notebook().setPreferences(Preferences()) }
            assertArrayEquals(bytes, file.readBytes())
            metadata.remove(name)
        }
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
        val draft = Draft(id(), "自🌱写\n".repeat(20_000), 0, 1, 19L, 500, 8,
            ink = List(20_000) { InkRange(5 * it + 1, 5 * it + 3) })
        book.save(draft)
        val file = File(folder.root, "${draft.id}.draft")
        val original = file.readBytes()
        assertTrue(ByteBuffer.wrap(original).int <= 4096)
        assertEquals(Head(draft.id, "自🌱写", "自🌱写", 19L), notebook().list().single())
        val moved = draft.copy(start = 10, end = 3, first = 98_000, offset = -5)
        book.savePosition(draft.id, 19L, 10, 3, 98_000, -5)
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

    @Test fun invalidInkNeverReplacesTheCurrentDraftOrCreatesHistory() {
        val book = notebook()
        val draft = Draft(id(), "甲🌱乙", 0, 0, 1, ink = listOf(InkRange(1, 3)))
        book.save(draft)
        val file = File(folder.root, "${draft.id}.draft")
        val original = file.readBytes()
        for (ranges in listOf(listOf(InkRange(-1, 1)), listOf(InkRange(1, 1)), listOf(InkRange(0, 5)),
                listOf(InkRange(2, 3)), listOf(InkRange(1, 2)), listOf(InkRange(0, 3), InkRange(1, 4)),
                listOf(InkRange(3, 4), InkRange(0, 1)))) {
            val invalid = draft.copy(ink = ranges)
            assertThrows(IllegalArgumentException::class.java) { book.save(invalid) }
            assertThrows(IllegalArgumentException::class.java) { book.protect(invalid, "手动保存") }
        }
        assertArrayEquals(original, file.readBytes())
        assertTrue(book.versions(draft.id).isEmpty())
    }

    @Test fun malformedAuthenticatedInkIsNotTreatedAsUnmarkedTextOrOverwritten() {
        val book = notebook()
        val draft = Draft(id(), "文", 0, 0, 1)
        val file = File(folder.root, "${draft.id}.draft")
        val metadata = JSONObject().put("title", "文").put("preview", "").put("length", 1)
            .put("updated", 1L).put("start", 0).put("end", 0)
        for (bad in listOf(byteArrayOf(-1), ByteBuffer.allocate(5).put(-1).putInt(Int.MAX_VALUE).array(),
                ByteBuffer.allocate(13).put(-1).putInt(1).putInt(0).putInt(2).array() + draft.text.encodeToByteArray())) {
            val bytes = record(draft.id, metadata, bad)
            file.writeBytes(bytes)
            assertThrows(IOException::class.java) { book.load(draft.id) }
            assertThrows(IOException::class.java) { book.save(draft) }
            assertArrayEquals(bytes, file.readBytes())
        }
    }

    @Test fun inkIsAuthenticatedWithTheExactHeaderEvenForIdenticalTextAndTime() {
        val book = notebook()
        val draft = Draft(id(), "甲乙", 0, 0, 1L, ink = listOf(InkRange(0, 1)))
        book.save(draft)
        val file = File(folder.root, "${draft.id}.draft")
        val original = file.readBytes()
        book.save(draft.copy(ink = listOf(InkRange(1, 2))))
        val changed = file.readBytes()
        val mixed = original.copyOfRange(0, 4 + ByteBuffer.wrap(original).int) +
            changed.copyOfRange(4 + ByteBuffer.wrap(changed).int, changed.size)
        file.writeBytes(mixed)
        assertEquals(draft.text, book.list().single().title)
        assertThrows(AEADBadTagException::class.java) { book.load(draft.id) }
        assertThrows(AEADBadTagException::class.java) { book.save(draft) }
        assertArrayEquals(mixed, file.readBytes())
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
