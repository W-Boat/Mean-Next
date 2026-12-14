package io.github.wboat.mean.next.markup

import io.github.wboat.mean.next.text.InkRange
import io.github.wboat.mean.next.text.clippedInk

internal enum class ReadingKind { PLAIN, PARAGRAPH, TABLE, CODE }

/** Absolute UTF-16 endpoints. The index holds no strings, styles or per-character maps. */
internal data class ReadingBlock(
    val start: Int, val end: Int, val kind: ReadingKind,
    val group: Int = start, val limit: Int = end, val columns: Int = 0,
)

private const val CHUNK = 1536
private const val COLUMNS = 24
private const val MAX_ROWS = 48
private const val MAX_BLOCKS = 50_000

private fun String.lineEnd(at: Int) = indexOf('\n', at).let { if (it == -1) length else it }
private fun String.trimCr(end: Int) = if (getOrNull(end - 1) == '\r') end - 1 else end

/** Run on a worker. Bound even a single paragraph, an unterminated fence or a very tall table. */
internal fun readingIndex(source: String, markdown: Boolean, check: () -> Unit = {}): List<ReadingBlock> {
    val result = ArrayList<ReadingBlock>()
    val fence = FenceState()
    fun chunks(start: Int, end: Int, kind: ReadingKind) {
        var at = start
        do {
            check()
            var to = minOf(at + CHUNK, end)
            if (to < end && source[to].isLowSurrogate()) to--
            if (kind == ReadingKind.CODE || kind == ReadingKind.PLAIN) {
                var lines = 0
                var split = -1
                for (i in at until to) {
                    if (source[i] != '\n') continue
                    split = i
                    if (++lines == MAX_ROWS) break
                }
                if (lines == MAX_ROWS || to < end && split > at) to = split
            }
            val last = if (to < end && source[to] == '\n') source.trimCr(to).coerceAtLeast(at) else to
            result += ReadingBlock(at, last, kind, start, end)
            at = if (to < end && source[to] == '\n') to + 1 else to
        } while (at < end)
    }
    fun boundary(at: Int, end: Int): Boolean {
        for (i in at until end) {
            if (i % 4096 == 0) check()
            fence.accept(source[i])
        }
        return fence.finishLine()
    }
    var at = 0
    while (at <= source.length) {
        check()
        // Dense newline-only inputs must not create one retained object per character.
        if (result.size >= MAX_BLOCKS) {
            chunks(at, source.length, ReadingKind.PLAIN)
            break
        }
        val next = source.lineEnd(at)
        val end = source.trimCr(next).coerceAtLeast(at)
        if (markdown && boundary(at, end)) {
            val body = minOf(next + 1, source.length)
            var closing = body
            while (closing < source.length) {
                check()
                val line = source.lineEnd(closing)
                if (boundary(closing, source.trimCr(line))) break
                closing = line + 1
            }
            val stop = minOf(closing, source.length)
            val codeEnd = if (stop > body && source[stop - 1] == '\n') source.trimCr(stop - 1) else stop
            chunks(body, codeEnd, ReadingKind.CODE)
            at = source.lineEnd(stop) + 1
            continue
        }
        if (markdown && end - at <= CHUNK && next < source.length && '|' in source.substring(at, end)) {
            val divider = source.lineEnd(next + 1)
            if (divider - next <= CHUNK && source.substring(next + 1, divider).isTableDivider()) {
                val columns = tableCells(source, at, end).size
                if (columns in 1..COLUMNS) {
                    val group = at
                    result += ReadingBlock(at, end, ReadingKind.TABLE, group, columns = columns)
                    at = divider + 1
                    while (at < source.length && result.size < MAX_BLOCKS) {
                        check()
                        val line = source.lineEnd(at)
                        val last = source.trimCr(line)
                        if (last - at > CHUNK || '|' !in source.substring(at, last) ||
                            tableCells(source, at, last).size !in 1..columns) break
                        result += ReadingBlock(at, last, ReadingKind.TABLE, group, columns = columns)
                        at = line + 1
                    }
                    continue
                }
            }
        }
        val kind = if (markdown && end - at <= CHUNK) ReadingKind.PARAGRAPH else ReadingKind.PLAIN
        chunks(at, end, kind)
        at = next + 1
    }
    return result
}

/** Keep pipes inside backticks, link destinations and escape pairs in the same cell. */
internal fun tableCells(source: String, start: Int, end: Int): List<IntRange> {
    val row = source.substring(start, end)
    val opaque = BooleanArray(row.length)
    for (mark in RowParser(row).inline(0)) {
        if (mark.kind == Kind.CODE || mark.kind == Kind.SYNTAX) opaque.fill(true, mark.start, mark.end)
    }
    val cells = ArrayList<IntRange>()
    fun cell(a: Int, b: Int) {
        var from = a
        var to = b
        while (from < to && row[from].isWhitespace()) from++
        while (from < to && row[to - 1].isWhitespace()) to--
        cells += start + from until start + to
    }
    var from = 0
    var i = 0
    while (i < row.length) {
        when {
            row[i] == '\\' -> i++
            row[i] == '|' && !opaque[i] -> {
                if (from != 0 || row.substring(0, i).isNotBlank()) cell(from, i)
                from = i + 1
            }
        }
        i++
    }
    if (row.substring(from).isNotBlank()) cell(from, row.length)
    return cells
}

internal fun List<ReadingBlock>.indexAt(offset: Int): Int {
    val found = binarySearchBy(offset) { it.start }
    if (found >= 0) return found
    val before = (-found - 2).coerceAtLeast(0)
    return if (offset > this[before].end && before < lastIndex) before + 1 else before
}

/** The last entry maps a caret just after the last displayed character, before any hidden suffix. */
internal class ReadingText(val text: String, val marks: List<Mark>, private val original: IntArray) {
    fun sourceAt(index: Int): Int {
        val i = index.coerceIn(0, text.length)
        return original[if (i > 0 && text.getOrNull(i)?.isLowSurrogate() == true) i - 1 else i]
    }

    fun displayAt(offset: Int): Int {
        val index = original.binarySearch(offset)
        return if (index >= 0) index else (-index - 1).coerceAtMost(text.length)
    }
}

/** Parse one bounded visible slice. A failed Markdown projection leaves the entire source readable. */
internal fun readingText(raw: String, start: Int, kind: ReadingKind, ink: List<InkRange>): ReadingText {
    val ai = ink.clippedInk(start, start + raw.length).map { Mark(it.start, it.end, Kind.AI) }
    fun literal() = ReadingText(raw, ai, IntArray(raw.length + 1) { start + it })
    if (kind == ReadingKind.PLAIN || kind == ReadingKind.CODE || raw.isBlank()) return literal()
    return try {
        val parser = RowParser(raw)
        val marks = if (kind == ReadingKind.TABLE) parser.inline(0) else parser.parse(false, false)
        project(raw, start, marks + ai)
    } catch (_: RuntimeException) {
        literal()
    }
}

private fun project(raw: String, start: Int, marks: List<Mark>): ReadingText {
    val hidden = BooleanArray(raw.length)
    val code = BooleanArray(raw.length)
    val chars = raw.toCharArray()
    val task = marks.firstOrNull { it.kind == Kind.TASK }
    val list = marks.any { it.kind == Kind.LIST }
    val heading = marks.firstOrNull { it.kind == Kind.HEADING }
    val quote = marks.any { it.kind == Kind.QUOTE }
    val leading = raw.indexOfFirst { !it.isWhitespace() && it != '>' }
    for (m in marks) when (m.kind) {
        Kind.SYNTAX -> {
            hidden.fill(true, m.start, m.end)
            if (list && task == null && m.start == leading) {
                hidden.fill(false, m.start, m.end)
                if (!raw[m.start].isDigit()) chars[m.start] = '•'
            }
        }
        Kind.TASK -> {
            hidden.fill(true, 0, m.start)
            chars[m.start] = if (m.value == 1) '☑' else '☐'
            hidden.fill(true, m.start + 1, m.end)
        }
        Kind.CODE -> code.fill(true, m.start, m.end)
        else -> Unit
    }
    if (quote || heading != null) {
        var i = 0
        while (i < raw.length && (hidden[i] || raw[i].isWhitespace())) hidden[i++] = true
    }
    if (heading != null) {
        val end = raw.trimEnd().length
        var i = end
        while (i > 0 && raw[i - 1] == '#') i--
        if (i in 1 until end && raw[i - 1].isWhitespace()) hidden.fill(true, i - 1, raw.length)
    }
    var i = 0
    while (i < raw.lastIndex) {
        if (raw[i] == '\\' && !code[i] && raw[i + 1] in "\\`*_{}[]()#+-.!|>~") hidden[i++] = true
        i++
    }
    val original = IntArray(raw.length + 1)
    val visible = IntArray(raw.length + 1)
    val text = StringBuilder()
    for (index in raw.indices) {
        visible[index] = text.length
        if (!hidden[index]) {
            original[text.length] = start + index
            text.append(chars[index])
        }
    }
    visible[raw.length] = text.length
    original[text.length] = if (text.isEmpty()) start else original[text.lastIndex] + 1
    val styles = marks.mapNotNull { m ->
        if (m.kind == Kind.SYNTAX) null else m.copy(start = visible[m.start], end = visible[m.end])
    }
    return ReadingText(text.toString(), styles, original.copyOf(text.length + 1))
}
