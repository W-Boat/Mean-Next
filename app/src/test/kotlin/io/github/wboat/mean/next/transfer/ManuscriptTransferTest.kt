package io.github.wboat.mean.next.transfer

import io.github.wboat.mean.next.store.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.charset.Charset
import java.util.zip.ZipInputStream
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class ManuscriptTransferTest {
    @get:Rule val directory = TemporaryFolder()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private fun db() = Notebook(directory.root) { key }

    @Test fun mixedEncodingsAreDecodedStrictlyAndMalformedOrOversizeInputsFailClosed() {
        val text = "山风\r\n🌱"
        for (encoding in listOf("UTF-8", "UTF-16LE", "UTF-16BE")) {
            val bytes = ("\uFEFF" + text).toByteArray(Charset.forName(encoding))
            assertEquals(SourceText("稿.MD", encoding, text, true), decodeSource("稿.MD", bytes))
        }
        val chinese = "中文写作".toByteArray(Charset.forName("GB18030"))
        assertEquals("中文写作", decodeSource("旧稿.txt", chinese).text)
        assertEquals("GB18030", decodeSource("旧稿.txt", chinese).encoding)
        assertThrows(IllegalArgumentException::class.java) { decodeSource("旧稿.txt", chinese, "UTF-8") }
        assertThrows(IllegalArgumentException::class.java) { decodeSource("a.txt", byteArrayOf(0x61, 0, 1)) }
        assertThrows(IllegalArgumentException::class.java) { decodeSource("a.txt", " \n".encodeToByteArray()) }
        assertThrows(IllegalArgumentException::class.java) { decodeSource("a.pdf", chinese) }
        assertArrayEquals(chinese, chinese.inputStream().readLimited(chinese.size))
        assertThrows(IllegalArgumentException::class.java) { chinese.inputStream().readLimited(chinese.size - 1) }
    }

    @Test fun splitUsesEditorHeadingsAndPreservesFencesPrefaceWhitespaceAndSurrogates() {
        val raw = "前文\r\n# 旧章\r\n```\n# 代码\n```\r\n第二章 雨\u2028🌿\n\n"
        val original = decodeSource("春.md", raw.encodeToByteArray())
        val parts = planImport(listOf(original), true, emptySequence())
        assertEquals(listOf("春", "旧章", "第二章 雨"), parts.map { it.title })
        assertEquals(raw, parts.joinToString("") { it.text })
        val leading = "\n\n# 雨\n"
        assertEquals(leading, planImport(listOf(original.copy(text = leading)), true, emptySequence()).single().text)
        assertThrows(IllegalArgumentException::class.java) {
            planImport(listOf(original.copy(text = "# 文\n".repeat(MAX_PARTS + 1))), true, emptySequence())
        }
    }

    @Test fun duplicatesUseEntireTextAcrossFilesAndExistingDraftsAndNeverOverwrite() {
        val a = decodeSource("同名.txt", "相同首行\n甲".encodeToByteArray())
        val b = a.copy(text = "相同首行\n乙", markdown = true)
        val db = db()
        val first = db.importParts(db.inspectImport(listOf(a), false), "", "雨季")
        val original = db.load(db.list().single().id)
        val items = db.inspectImport(listOf(a, b, b), false)
        assertEquals(listOf(true, false, true), items.map { it.duplicate })
        db.importParts(items.filterNot { it.duplicate }, first.book, null)
        val reopened = this.db()
        val chapters = reopened.shelf().chapters(first.book, reopened.list()).map { reopened.load(it.id) }
        assertEquals(original, chapters.first())
        assertEquals(listOf(a.text, b.text), chapters.map { it.text })
        assertEquals(listOf(0, 1), chapters.map { it.format })
        assertEquals(chapters.map { it.id }.toSet(), reopened.privatePapers())
        assertThrows(IllegalArgumentException::class.java) { db.importParts(items, "missing", null) }
        assertThrows(IllegalArgumentException::class.java) { db.importParts(items, "", "雨季") }
        assertEquals(2, db.list().size)
    }

    @Test fun exportUsesShelfOrderOmitsTrashDisclosesArchivedAndRejectsStalePreviewBeforeOpeningOutput() {
        val db = db()
        val imported = db.importParts(listOf(ImportPart("../危险", "一\r\n", true, false),
            ImportPart("../危险", "二🌱", false, false), ImportPart("丢弃", "三", false, false)), "", "春天")
        val shelf = db.shelf()
        val (first, second, third) = shelf.chapters(imported.book, db.list()).map { it.id }
        db.saveShelf(shelf.copy(places = shelf.places + mapOf(second to shelf.place(second).copy(order = 0, archived = true),
            third to shelf.place(third).copy(trashed = 123L))))
        assertThrows(IllegalArgumentException::class.java) { db.exportPlan(imported.book, BookExport.TEXT, "") }
        assertEquals(1, db.exportPlan(imported.book, BookExport.TEXT, "", includePrivate = true).chapters.size)
        val plan = db.exportPlan(imported.book, BookExport.MARKDOWN, "\n---\n", true, true)
        assertEquals(2, plan.privateCount)
        assertEquals(1, plan.archivedCount)
        assertEquals("二🌱\n---\n一\r\n", plan.sample)
        val merged = ByteArrayOutputStream()
        db.writeExport(plan) { merged }
        assertEquals(plan.sample, merged.toByteArray().decodeToString())
        val zip = ByteArrayOutputStream()
        db.writeExport(db.exportPlan(imported.book, BookExport.ZIP, "", true, true)) { zip }
        ZipInputStream(zip.toByteArray().inputStream()).use { input ->
            val names = mutableSetOf<String>()
            for (id in listOf(second, first)) {
                val name = requireNotNull(input.nextEntry).name
                assertFalse('/' in name || '\\' in name)
                assertTrue(names.add(name))
                assertTrue(name.endsWith(if (id == first) ".md" else ".txt"))
                assertEquals(db.load(id).text, input.readBytes().decodeToString())
            }
            assertNull(input.nextEntry)
        }
        assertThrows(IOException::class.java) {
            db.writeExport(plan) { object : OutputStream() { override fun write(b: Int) = throw IOException() } }
        }
        db.save(db.load(first).copy(text = "已改动"))
        assertThrows(IllegalArgumentException::class.java) {
            db.writeExport(plan) { throw AssertionError("opened a stale export") }
        }
    }
}
