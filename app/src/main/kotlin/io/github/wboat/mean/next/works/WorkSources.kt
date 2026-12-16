package io.github.wboat.mean.next.works

import io.github.wboat.mean.next.store.Book
import io.github.wboat.mean.next.store.Head
import io.github.wboat.mean.next.store.Note
import io.github.wboat.mean.next.store.Shelf

internal const val CONTEXT_LIMIT = 4096
internal const val CANDIDATE = "候选·章节摘要"
internal val noteKinds = listOf("作品简介", "人物", "地点", "时间线", "世界观", "伏笔", "写作风格", "禁止事项", "章节摘要")

internal fun String.workClip(limit: Int): String = take(limit).dropLastWhile { it.isHighSurrogate() }

internal fun allowsWorkContext(connected: Boolean, sensing: Boolean, auto: Boolean, quick: Boolean, continuous: Boolean) =
    connected && sensing && !auto && !quick && !continuous

/** Resolve the book from the draft, never from the last shelf page the author visited. */
internal fun Shelf.ownerOf(id: String, privateIds: Set<String>): Book? {
    val p = place(id)
    if (id in privateIds || p.trashed != 0L || p.book.isBlank()) return null
    return books.singleOrNull { it.id == p.book }
}

internal class WorkSources(shelf: Shelf, val book: Book, heads: List<Head>, privateIds: Set<String>) {
    private val order = shelf.chapters(book.id, heads).filter { shelf.place(it.id).book == book.id }
    val chapters = order.filter { it.id !in privateIds && shelf.place(it.id).trashed == 0L }
    private val ids = chapters.mapTo(hashSetOf()) { it.id }
    val notes = book.notes.filter { it.source.isEmpty() || it.source in ids }
    val confirmed = notes.filter { it.kind in noteKinds && it.text.isNotBlank() }

    // Don't silently replace a private neighbour with a more distant public chapter.
    fun neighbours(id: String): List<Head> {
        if (id !in ids) return emptyList()
        val at = order.indexOfFirst { it.id == id }
        return listOfNotNull(order.getOrNull(at - 1), order.getOrNull(at + 1)).filter { it.id in ids }
    }
}

private const val breaks = "\r\n\u2028\u2029"
private const val endings = "。！？!?…"
private const val closing = "’”」』）》】\"'"

/** At a sentence boundary use the sentence just written, including its closing quotes. */
internal fun passageAt(text: String, offset: Int, sentence: Boolean): String {
    if (text.isEmpty()) return ""
    var i = offset.coerceIn(0, text.length)
    while (i > 0 && text[i - 1].isWhitespace()) i--
    var j = i
    if (sentence) {
        while (i > 0 && text[i - 1] in closing) i--
        while (i > 0 && text[i - 1] in endings) i--
    }
    fun boundary(c: Char) = c in breaks || sentence && c in endings
    if (i == j || text[i] in closing) {
        while (j < text.length && !boundary(text[j])) j++
    }
    while (i > 0 && !boundary(text[i - 1])) i--
    if (sentence) while (j < text.length && (text[j] in endings || text[j] in closing)) j++
    return text.substring(i, j).trim()
}

/** Extract actual sentences at the start, middle and end. No model call or invented text. */
internal fun chapterDigest(text: String): String {
    val seen = linkedSetOf<String>()
    for (seed in listOf(0, text.length / 2, text.length)) {
        var at = seed
        while (at < text.length && text[at].isWhitespace()) at++
        if (at < text.length) at++
        val sentence = passageAt(text, at, true).workClip(140)
        if (sentence.isNotBlank()) seen += sentence
    }
    return seen.joinToString("\n")
}

internal fun sourceRange(text: String, note: String): IntRange? {
    for (line in note.lineSequence()) {
        if (line.isBlank()) continue
        val at = text.indexOf(line)
        if (at >= 0) return at until at + line.length
    }
    return null
}

internal data class WorkExcerpt(val title: String, val text: String) {
    fun render(): String {
        val heading = "【${title.workClip(80)}】\n"
        return heading + text.workClip(CONTEXT_LIMIT - heading.length)
    }
}

internal fun tokenEstimate(value: String): Int {
    var ascii = 0
    var other = 0
    for (ch in value) if (ch.code < 128) ascii++ else if (!ch.isLowSurrogate()) other++
    return other + (ascii + 3) / 4
}

/** One matching paragraph per chapter; read sequentially, retaining only bounded excerpts. */
internal fun WorkSources.matches(query: String, read: (String) -> String): List<WorkExcerpt> {
    val term = query.trim().takeIf { it.isNotEmpty() } ?: return emptyList()
    return chapters.asSequence().mapNotNull { head ->
        val text = read(head.id)
        val index = text.indexOf(term, ignoreCase = true)
        if (index < 0) return@mapNotNull null
        var from = (index - 240).coerceAtLeast(0)
        if (text[from].isLowSurrogate()) from++
        val start = (text.lastIndexOfAny(breaks.toCharArray(), index - 1) + 1).coerceAtLeast(from)
        val end = text.indexOfAny(breaks.toCharArray(), index + term.length).takeIf { it >= 0 } ?: text.length
        WorkExcerpt(head.title, text.substring(start, minOf(end, index + term.length + 240)).workClip(600))
    }.take(12).toList()
}
