package io.github.wboat.mean.next.transfer

import io.github.wboat.mean.next.revision.outline
import io.github.wboat.mean.next.revision.lineBreak
import io.github.wboat.mean.next.store.*
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal const val MAX_INPUT_BYTES = 8 * 1024 * 1024
internal const val MAX_INPUT_FILES = 64
internal const val MAX_PARTS = 500
internal const val MAX_SPLIT_LINES = 100_000

internal fun InputStream.readLimited(remaining: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val n = read(buffer, 0, minOf(buffer.size, remaining - out.size() + 1))
        if (n < 0) return out.toByteArray()
        require(n > 0 && n <= remaining - out.size())
        out.write(buffer, 0, n)
    }
}

internal data class SourceText(val file: String, val encoding: String, val text: String, val markdown: Boolean)

// Decode strictly. Never replace an undecodable byte with a glyph and silently save the result.
internal fun decodeSource(file: String, bytes: ByteArray, forceEncoding: String? = null): SourceText {
    val extension = file.substringAfterLast('.', "").lowercase()
    require(extension in setOf("txt", "md", "markdown", "mdown"))
    val bom = when {
        bytes.size >= 3 && bytes[0] == 0xef.toByte() && bytes[1] == 0xbb.toByte() && bytes[2] == 0xbf.toByte() -> "UTF-8"
        bytes.size >= 2 && bytes[0] == 0xff.toByte() && bytes[1] == 0xfe.toByte() -> "UTF-16LE"
        bytes.size >= 2 && bytes[0] == 0xfe.toByte() && bytes[1] == 0xff.toByte() -> "UTF-16BE"
        else -> null
    }
    val start = when (bom) { null -> 0; "UTF-8" -> 3; else -> 2 }
    val options = (forceEncoding ?: bom)?.let { listOf(it) } ?: listOf("UTF-8", "GB18030")
    for (name in options) {
        val text = try {
            Charset.forName(name).newDecoder().decode(ByteBuffer.wrap(bytes, start, bytes.size - start)).toString()
        } catch (_: CharacterCodingException) { continue }
        if (text.isBlank() || text.any { it < ' ' && it !in "\n\r\t\u000c" }) continue
        return SourceText(file, name, text, extension != "txt")
    }
    throw IllegalArgumentException("Encoding or empty file")
}

private fun fingerprint(text: String) = MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).toList()
private fun String.capped(limit: Int) = take(limit).dropLastWhile { it.isHighSurrogate() }
private fun String.title() = filterNot { it.isISOControl() || it in "\u2028\u2029" }.trim().capped(60).ifBlank { "未命名" }

internal data class ImportPart(val title: String, val text: String, val markdown: Boolean, val duplicate: Boolean)

// Use exactly the editor's heading rules (including fenced code). Keep prefaces, title lines,
// CRLF and trailing whitespace, so joining all parts with an empty separator is lossless.
internal fun planImport(sources: List<SourceText>, split: Boolean, existing: Sequence<String>): List<ImportPart> {
    val seen = existing.map(::fingerprint).toMutableSet()
    return buildList {
        for (source in sources) {
            val text = source.text
            // Avoid materialising an unbounded outline for a file consisting of millions
            // of very short headings. A long document can still be imported as one draft.
            if (split) {
                var lines = 1
                text.forEachIndexed { i, c ->
                    if (c.lineBreak() && !(c == '\n' && i > 0 && text[i - 1] == '\r')) require(++lines <= MAX_SPLIT_LINES)
                }
            }
            val headings = if (split) text.outline(source.markdown) else emptyList()
            require(headings.size <= MAX_PARTS)
            val base = source.file.substringBeforeLast('.').title()
            fun addPart(name: String, from: Int, to: Int) {
                require(size < MAX_PARTS)
                val body = text.substring(from, to)
                add(ImportPart(name.title(), body, source.markdown, !seen.add(fingerprint(body))))
            }
            val prefix = headings.firstOrNull()?.start ?: text.length
            val preface = prefix > 0 && text.substring(0, prefix).isNotBlank()
            if (preface) addPart(base, 0, prefix)
            headings.forEachIndexed { i, heading ->
                addPart(heading.title, if (i == 0 && !preface) 0 else heading.start,
                    headings.getOrNull(i + 1)?.start ?: text.length)
            }
        }
    }
}

internal fun Notebook.inspectImport(sources: List<SourceText>, split: Boolean): List<ImportPart> =
    planImport(sources, split, list().asSequence().map { load(it.id).text })

internal data class Imported(val book: String, val count: Int)

internal fun Notebook.importParts(parts: List<ImportPart>, book: String, newTitle: String?): Imported {
    require(parts.size in 1..MAX_PARTS)
    val shelf = shelf()
    val created = newTitle?.let {
        require(it.isNotBlank() && it.trim() == it.title() && shelf.books.none { b -> b.title == it.trim() })
        Book(UUID.randomUUID().toString(), it.trim())
    }
    val target = created?.id ?: book
    require(created != null || target.isEmpty() || shelf.books.any { it.id == target })
    val latest = shelf.places.values.filter { it.book == target && it.volume.isEmpty() }.maxOfOrNull { it.order } ?: 0
    require(latest <= Int.MAX_VALUE - parts.size)
    val ids = parts.map { UUID.randomUUID().toString() }
    val places = shelf.places.toMutableMap()
    parts.forEachIndexed { index, part ->
        places[ids[index]] = Place(book = target, title = part.title, order = latest + 1 + index)
    }
    val next = shelf.copy(books = shelf.books + listOfNotNull(created), places = places)
    require(Shelf.decode(next.encode()) == next)
    // Never expose an unmarked draft, even if the provider runs out of storage halfway through.
    setPrivatePapers(privatePapers() + ids)
    val now = System.currentTimeMillis()
    parts.forEachIndexed { index, part ->
        save(Draft(ids[index], part.text, 0, 0, now - index, format = if (part.markdown) 1 else 0))
    }
    saveShelf(next)
    return Imported(target, parts.size)
}

internal enum class BookExport(val label: String, val type: String, val suffix: String) {
    TEXT("合并 TXT", "text/plain", "txt"), MARKDOWN("合并 Markdown", "text/markdown", "md"),
    ZIP("逐章 ZIP", "application/zip", "zip")
}

internal fun safeFilename(title: String): String = title.title().map {
    if (it in "\\/:*?\"<>|\u202a\u202b\u202c\u202d\u202e\u2066\u2067\u2068\u2069") '_' else it
}.joinToString("").trim(' ', '.').ifBlank { "文稿" }

internal data class ExportChapter(val name: String, val id: String, val hash: List<Byte>, val sample: String)
internal data class ExportPlan(val book: Book, val kind: BookExport, val separator: String,
    val chapters: List<ExportChapter>, val privateCount: Int, val archivedCount: Int, val sample: String,
    val includePrivate: Boolean, val includeArchived: Boolean) {
    val filename get() = safeFilename(book.title) + "." + kind.suffix
}

internal fun Notebook.exportPlan(bookId: String, kind: BookExport, separator: String,
    includePrivate: Boolean = false, includeArchived: Boolean = false): ExportPlan {
    val shelf = shelf()
    val book = shelf.books.single { it.id == bookId }
    val privateIds = privatePapers()
    val heads = shelf.chapters(bookId, list()).filter {
        (includePrivate || it.id !in privateIds) && (includeArchived || !shelf.place(it.id).archived)
    }
    require(heads.isNotEmpty())
    val inheritMarkdown by lazy { preferences().markdown }
    val sample = StringBuilder()
    val chapters = heads.mapIndexed { index, head ->
        val draft = load(head.id)
        val ext = if (draft.format == 1 || draft.format == -1 && inheritMarkdown) "md" else "txt"
        val name = "${(index + 1).toString().padStart(4, '0')} ${safeFilename(head.title)}.$ext"
        if (sample.length < 480) {
            if (index > 0) sample.append(separator)
            sample.append(draft.text.capped(480))
        }
        ExportChapter(name, head.id, fingerprint(draft.text), draft.text.capped(140))
    }
    return ExportPlan(book, kind, separator, chapters, heads.count { it.id in privateIds },
        heads.count { shelf.place(it.id).archived }, sample.toString().capped(480), includePrivate, includeArchived)
}

// Hold only one chapter at a time. Do not export any chapter added after the preview.
internal fun Notebook.writeExport(plan: ExportPlan, open: () -> OutputStream) {
    require(exportPlan(plan.book.id, plan.kind, plan.separator, plan.includePrivate, plan.includeArchived) == plan)
    open().buffered().use { out ->
        if (plan.kind == BookExport.ZIP) {
            ZipOutputStream(out).use { zip ->
                for (chapter in plan.chapters) {
                    zip.putNextEntry(ZipEntry(chapter.name))
                    zip.write(load(chapter.id).text.encodeToByteArray())
                    zip.closeEntry()
                }
            }
        } else {
            val separator = plan.separator.encodeToByteArray()
            plan.chapters.forEachIndexed { index, chapter ->
                if (index > 0) out.write(separator)
                out.write(load(chapter.id).text.encodeToByteArray())
            }
        }
    }
}
