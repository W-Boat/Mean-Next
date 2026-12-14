package io.github.wboat.mean.next.store

import io.github.wboat.mean.next.text.InkRange
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import java.util.UUID
import javax.crypto.AEADBadTagException
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class HistoryTest {
    @get:Rule val folder = TemporaryFolder()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private fun notebook() = Notebook(folder.root) { key }
    private fun id() = UUID.randomUUID().toString()
    private fun snapshot(id: String, key: String) = Snapshot(File(folder.root, "history"), id, key).file

    @Test fun clearProtectsTheExactLastRevisionAndReadingHistoryNeverChangesTheCurrentPaper() {
        val book = notebook()
        val draft = Draft(id(), "# 车票\n她把车票放回了口袋。", 1, 3, 10L, ink = listOf(InkRange(5, 7), InkRange(9, 12)))
        book.save(draft)
        book.savePosition(draft.id, 10L, 6, 2, 4, -3)
        val before = book.load(draft.id)
        assertEquals(draft.copy(start = 6, end = 2, first = 4, offset = -3), before)
        val cleared = Draft(draft.id, "", 0, 0, 11L)
        book.setLastId(draft.id)
        book.save(cleared)
        val reopened = notebook()
        val entry = reopened.versions(draft.id).single()
        assertEquals("清空前", entry.reason)
        assertEquals("车票", entry.title)
        assertEquals("她把车票放回了口袋。", entry.preview)
        assertFalse(snapshot(draft.id, entry.key).readBytes().decodeToString().contains("车票"))
        assertEquals(before, reopened.readVersion(draft.id, entry.key))
        assertEquals(before, notebook().readVersion(draft.id, entry.key))
        assertEquals(draft.id, reopened.lastId())
        assertEquals(cleared, reopened.load(draft.id))
        assertEquals(1, reopened.list().size)
        assertThrows(IllegalArgumentException::class.java) { book.readVersion(draft.id, "../mind") }
        val restored = reopened.readVersion(draft.id, entry.key).copy(updated = 12L)
        reopened.save(restored)
        assertEquals(restored, notebook().load(draft.id))
    }

    @Test fun identicalWordsWithDifferentInkRemainIndependentlyRestorableAfterDoubleProtection() {
        val book = notebook()
        val saved = Draft(id(), "另一种写法", 0, 0, 1L, ink = listOf(InkRange(0, 2)))
        val unsaved = saved.copy(updated = 2L, ink = listOf(InkRange(2, 5)))
        book.save(saved)
        book.protect(unsaved, "清空前")
        book.save(Draft(saved.id, "", 0, 0, 3L))
        val reopened = notebook()
        val copies = reopened.versions(saved.id).map { reopened.readVersion(saved.id, it.key) }
        assertEquals(listOf(saved, unsaved), copies)
    }

    @Test fun identicalWordsWithDifferentFormatsDoNotMerge() {
        val book = notebook()
        val plain = Draft(id(), "# 标题", 0, 0, 1L, format = 0)
        val markdown = plain.copy(format = 1)
        book.protect(plain, "手动保存")
        book.protect(markdown, "手动保存")
        val restored = book.versions(plain.id).map { notebook().readVersion(plain.id, it.key) }
        assertEquals(listOf(markdown, plain), restored)
    }

    @Test fun checkpointsKeepSmallUnsavedChangesAndCanRestoreEmptyPapersWithoutChangingTheDraft() {
        val book = notebook()
        val saved = Draft(id(), "正文".repeat(100), 3, 1, 12L, 1, -8, listOf(InkRange(1, 3)), format = 1)
        book.save(saved)
        val changed = saved.copy(text = saved.text + "。", updated = 13L)
        val empty = Draft(saved.id, "", 0, 0, 14L, format = 0)
        book.checkpoint(saved)
        book.checkpoint(changed)
        book.checkpoint(changed)
        book.checkpoint(empty)
        val reopened = notebook()
        val history = reopened.versions(saved.id)
        assertTrue(history.all { it.reason == "批量修改前" })
        assertEquals(listOf(empty, changed, saved), history.map { reopened.readVersion(saved.id, it.key) })
        assertEquals(saved, reopened.load(saved.id))
    }

    @Test fun damagedCheckpointIsNeverAcceptedAsAnExistingRecoveryPoint() {
        val book = notebook()
        val original = Draft(id(), "要整理的文字", 0, 0, 1L)
        book.checkpoint(original)
        val version = book.versions(original.id).single()
        val file = snapshot(original.id, version.key)
        val damaged = file.readBytes()
        damaged[damaged.lastIndex] = (damaged.last().toInt() xor 1).toByte()
        file.writeBytes(damaged)
        book.checkpoint(original)
        val replacement = book.versions(original.id).first()
        assertTrue(replacement.key != version.key)
        assertEquals(original, notebook().readVersion(original.id, replacement.key))
        assertArrayEquals(damaged, file.readBytes())
    }

    @Test fun aFailedProtectionCannotEmptyTheOnlyReadableCopy() {
        val book = notebook()
        val original = Draft(id(), "不能丢的原句", 1, 2, 1L)
        book.save(original)
        val file = File(folder.root, "${original.id}.draft")
        val bytes = file.readBytes()
        folder.newFile("history") // Directory creation has to fail deterministically, even when running as root.
        assertThrows(IOException::class.java) { book.checkpoint(original) }
        assertThrows(IOException::class.java) { book.save(Draft(original.id, "", 0, 0, 2L)) }
        assertArrayEquals(bytes, file.readBytes())
        assertEquals(original, notebook().load(original.id))
    }

    @Test fun duplicateRequestsCoalesceWhileFreshTextRemainsRestorable() {
        val book = notebook()
        val original = Draft(id(), "文字".repeat(100), 2, 1, 10L)
        book.save(original)
        book.protect(original, "采纳前")
        book.protect(original, "采纳前")
        book.save(Draft(original.id, "完全不同的正文", 0, 0, 11L))
        val entry = book.versions(original.id).single()
        assertEquals("采纳前", entry.reason)
        assertEquals(original, book.readVersion(original.id, entry.key))
        val changed = original.copy(text = original.text + "。", updated = 20L)
        book.protect(changed, "采纳前")
        val newest = notebook().versions(original.id).single()
        assertTrue(newest.time > entry.time)
        assertEquals(changed, book.readVersion(original.id, newest.key))
        book.save(Draft(original.id, "又换了一整篇", 0, 0, 12L))
        assertEquals(listOf("整篇替换前", "采纳前"), book.versions(original.id).map { it.reason })
    }

    @Test fun clearingCannotCoalesceAwayAProtectedUnsavedEdit() {
        val book = notebook()
        val old = Draft(id(), "长稿".repeat(100), 0, 1, 1L)
        val latest = old.copy(text = old.text + "！", updated = 2L)
        book.save(old)
        book.protect(latest, "清空前")
        book.save(Draft(old.id, "", 0, 0, 3L))
        val restored = book.versions(old.id).map { book.readVersion(old.id, it.key) }
        assertTrue(latest in restored)
    }

    @Test fun historyIsBoundToBothPaperAndKeyAndDamagedCopiesAreNeverRecycled() {
        val book = notebook()
        val a = Draft(id(), "独立的原稿", 1, 3, 21L)
        val b = a.copy(id = id(), text = "第二篇的原稿")
        book.protect(a, "采纳前")
        book.protect(b, "采纳前")
        val entry = book.versions(a.id).single()
        val damaged = snapshot(a.id, entry.key)
        val copied = snapshot(b.id, entry.key)
        damaged.copyTo(copied)
        assertThrows(AEADBadTagException::class.java) { book.readVersion(b.id, entry.key) }
        assertEquals(b, book.readVersion(b.id, book.versions(b.id).single().key))
        val bytes = damaged.readBytes()
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        damaged.writeBytes(bytes)
        assertThrows(AEADBadTagException::class.java) { book.readVersion(a.id, entry.key) }
        repeat(VERSIONS_PER_PAPER + 3) { index ->
            book.protect(a.copy(text = "一篇新稿 $index", updated = index.toLong()), "手动")
        }
        assertEquals(VERSIONS_PER_PAPER, book.versions(a.id).size)
        assertEquals("一篇新稿 ${VERSIONS_PER_PAPER + 2}", book.versions(a.id).first().title)
        assertArrayEquals(bytes, damaged.readBytes())
        assertTrue(copied.exists())
    }

    @Test fun globalCapacityRetiresOldestReadableRecordsAcrossPapersOnlyAsNeeded() {
        val other = Snapshot(folder.root, id(), id())
        val paper = Snapshot(folder.root, id(), id())
        other.file.writeBytes(ByteArray(1024))
        paper.file.writeBytes(ByteArray(256))
        assertTrue(other.file.setLastModified(1_000_000L))
        val files = listOf(paper, other)
        val plan = retirementPlan(files, paper.id, null, HISTORY_BYTES - 256) { true }
        assertEquals(listOf(other), plan)
        assertTrue(other.file.exists())
        assertThrows(IOException::class.java) {
            retirementPlan(files, paper.id, null, HISTORY_BYTES - 256) { it != other }
        }
        assertThrows(IOException::class.java) {
            retirementPlan(emptyList(), paper.id, null, HISTORY_BYTES + 1) { true }
        }
    }
}
