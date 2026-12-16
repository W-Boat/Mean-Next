package io.github.wboat.mean.next.backup

import io.github.wboat.mean.next.store.*
import io.github.wboat.mean.next.text.InkRange
import io.github.wboat.mean.next.tools.Toolbox
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.UUID

private const val BODY = 12 * 1024 * 1024
internal const val PAPERS = 20_000
internal fun DataInputStream.count(limit: Int) = readInt().also { require(it in 0..limit) }
internal fun DataOutputStream.field(value: String, limit: Int = 512) {
    require(value.length <= limit)
    val bytes = value.encodeToByteArray(throwOnInvalidSequence = true)
    require(bytes.size <= limit)
    writeInt(bytes.size)
    write(bytes)
}
internal fun DataInputStream.field(limit: Int = 512) = ByteArray(count(limit)).also { readFully(it) }
    .decodeToString(throwOnInvalidSequence = true)
internal fun String.paperId() = also { require(UUID.fromString(it).toString() == it) }

internal fun DataOutputStream.paper(d: Draft) {
    field(d.text, BODY)
    writeInt(d.start); writeInt(d.end); writeLong(d.updated)
    writeInt(d.first); writeInt(d.offset); writeInt(d.format)
    require(d.ink.size <= 200_000)
    writeInt(d.ink.size)
    d.ink.forEach { (start, end) -> writeInt(start); writeInt(end) }
}
internal fun DataInputStream.paper(id: String): Draft {
    val text = field(BODY)
    val start = count(text.length); val end = count(text.length); val updated = readLong()
    val first = count(text.length); val offset = readInt(); val format = readInt()
    require(format in -1..1 && offset in -10_000_000..10_000_000 && updated >= 0)
    var last = 0
    val ink = List(count(minOf(text.length, 200_000))) {
        val a = count(text.length); val b = count(text.length)
        require(a >= last && b > a && !text[a].isLowSurrogate() && text.getOrNull(b)?.isLowSurrogate() != true)
        last = b
        InkRange(a, b)
    }
    return Draft(id, text, start, end, updated, first, offset, ink, format)
}

// Use a positive list: adding a credential to Preferences cannot add it to an archive.
internal fun DataOutputStream.writing(p: Preferences) = with(p) {
    writeFloat(p.size); writeFloat(p.spacing)
    listOf(gap, indent, comma, rules, ruleAlpha, ruleShift, focus, margin, toolRows).forEach { writeInt(it) }
    listOf(dark, breathe, motion, serif, warm, strip, markdown, pairs, erasePairs, exitQuotes,
        autoList, blankLine, tapEnd, spaces, markAi, centered, smooth, elastic, shortcuts, p.count,
        punctuation, englishWords, copyGap, copyTrim, exportGap, exportTrim).forEach { writeBoolean(it) }
    field(canonicalTools(toolbar), 256_000)
}
private fun canonicalTools(raw: String): String {
    if (raw.isBlank()) return ""
    require(raw.length <= 64_000)
    // The only nested values are lists of templates and pinned ids. Reject deep
    // input before JSONObject, including its permissive comment syntax.
    var quoted = false
    var escape = false
    var depth = 0
    for (c in raw) {
        if (escape) { escape = false; continue }
        if (quoted && c == '\\') { escape = true; continue }
        if (c == '"') quoted = !quoted
        if (!quoted) when (c) {
            '[', '{' -> require(++depth <= 4)
            ']', '}' -> require(--depth >= 0)
            '/', '#', '\'' -> error("Unexpected toolbar token")
        }
    }
    require(depth == 0 && !quoted)
    return requireNotNull(Toolbox.decode(raw).encode())
}
internal fun DataInputStream.writing() = Preferences(
    size = readFloat(), spacing = readFloat().also { require(it in .5f..6f) },
    gap = readInt(), indent = readInt(), comma = readInt(), rules = readInt(), ruleAlpha = readInt(),
    ruleShift = readInt(), focus = readInt(), margin = readInt(), toolRows = readInt(),
    dark = readBoolean(), breathe = readBoolean(), motion = readBoolean(), serif = readBoolean(),
    warm = readBoolean(), strip = readBoolean(), markdown = readBoolean(), pairs = readBoolean(),
    erasePairs = readBoolean(), exitQuotes = readBoolean(), autoList = readBoolean(), blankLine = readBoolean(),
    tapEnd = readBoolean(), spaces = readBoolean(), markAi = readBoolean(), centered = readBoolean(),
    smooth = readBoolean(), elastic = readBoolean(), shortcuts = readBoolean(), count = readBoolean(),
    punctuation = readBoolean(), englishWords = readBoolean(), copyGap = readBoolean(), copyTrim = readBoolean(),
    exportGap = readBoolean(), exportTrim = readBoolean(), toolbar = canonicalTools(field(256_000)),
).validated()

internal fun DataOutputStream.catalog(shelf: Shelf) {
    require(shelf.books.size <= 2_000 && shelf.places.size <= PAPERS)
    writeInt(shelf.books.size)
    for (b in shelf.books) {
        field(b.id); field(b.title, 8192); field(b.lastRead)
        require(b.volumes.size <= 2_000 && b.notes.size <= 10_000)
        writeInt(b.volumes.size)
        b.volumes.forEach { field(it.id); field(it.name, 8192) }
        writeInt(b.notes.size)
        b.notes.forEach { field(it.id); field(it.kind); field(it.text, 1_048_576); field(it.source) }
    }
    writeInt(shelf.places.size)
    shelf.places.forEach { (id, p) ->
        field(id.paperId()); field(p.book); field(p.volume); field(p.title, 8192); writeInt(p.order)
        writeBoolean(p.favorite); writeBoolean(p.archived); writeLong(p.trashed); writeInt(p.bookmark); writeInt(p.progress)
    }
}
internal fun DataInputStream.catalog(): Shelf {
    var budget = 16_777_216
    fun part(limit: Int = 512) = field(minOf(limit, budget)).also { budget -= it.length + 12; require(budget >= 0) }
    var remaining = 40_000
    fun rows(limit: Int) = count(minOf(limit, remaining)).also { remaining -= it }
    val books = List(rows(2000)) {
        val id = part(); val title = part(8192); val lastRead = part()
        val volumes = List(rows(2000)) { Volume(part(), part(8192)) }
        val notes = List(rows(10000)) { Note(part(), part(), part(1_048_576), part()) }
        require(id.isNotBlank() && title.isNotBlank() && volumes.all { it.id.isNotBlank() && it.name.isNotBlank() })
        require(volumes.distinctBy { it.id }.size == volumes.size && notes.distinctBy { it.id }.size == notes.size)
        Book(id, title, volumes, notes, lastRead = lastRead)
    }
    val directories = books.associate { b -> b.id to b.volumes.map { it.id }.toSet() }
    require(directories.size == books.size)
    val places = buildMap<String, Place> {
        repeat(count(PAPERS)) {
            val id = part().paperId(); val book = part(); val volume = part()
            require(book.isEmpty() || book in directories)
            require(volume.isEmpty() || volume in directories[book].orEmpty())
            val p = Place(book, volume, part(8192), readInt(), readBoolean(), readBoolean(), readLong(), readInt(), readInt())
            require(p.trashed >= 0 && p.bookmark >= -1 && p.progress >= 0 && put(id, p) == null)
        }
    }
    return Shelf(books, places)
}
