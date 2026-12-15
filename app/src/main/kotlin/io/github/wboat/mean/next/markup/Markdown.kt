package io.github.wboat.mean.next.markup

internal enum class Kind {
    HEADING, BOLD, ITALIC, STRIKE, CODE, BLOCK, QUOTE, LIST, TASK, RULE, LINK, TABLE, CELL, SYNTAX, AI,
}

/** All boundaries are half-open UTF-16 offsets into the unchanged source. */
internal data class Mark(val start: Int, val end: Int, val kind: Kind, val value: Int = 0)

internal class Markdown {
    private data class Row(val source: String, val table: Boolean, val header: Boolean)

    // Keys have no absolute offsets. An insertion above the viewport can reuse untouched rows.
    private val cache = LinkedHashMap<Row, List<Mark>>(128, .75f, true)

    fun clear() = cache.clear()

    fun parse(source: String, prefix: FenceState = FenceState(), cursor: Int = -1, anchor: Int = cursor): List<Mark> {
        val result = ArrayList<Mark>()
        val state = prefix.copy()
        val lines = source.split('\n')
        var offset = 0
        var table = false
        for ((index, raw) in lines.withIndex()) {
            val line = raw.removeSuffix("\r")
            val end = offset + raw.length
            val next = if (index < lines.lastIndex) end + 1 else end
            val active = cursor in offset until end || anchor != cursor && minOf(cursor, anchor) < end && maxOf(cursor, anchor) >= offset
            val whole = state.atLineStart
            val code = state.inside
            for (c in line) state.accept(c)
            val boundary = state.finishLine()
            if (code || boundary) {
                if (next > offset) result += Mark(offset, next, Kind.BLOCK)
                if (boundary && !active && cursor != end && end > offset) result += Mark(offset, end, Kind.SYNTAX)
                table = false
            } else if (line.isNotBlank()) {
                val pipes = '|' in line
                val header = pipes && lines.getOrNull(index + 1)?.isTableDivider() == true
                table = whole && pipes && (table || header || line.isTableDivider() ||
                    line.trim().let { it.length > 1 && it.first() == '|' && it.last() == '|' })
                val marks = if (whole) cached(Row(line, table, header)) else RowParser(line).inline(0)
                val task = marks.firstOrNull { it.kind == Kind.TASK }
                for (mark in marks) {
                    if (active && mark.kind == Kind.SYNTAX) continue
                    val style = if (mark.kind != Kind.LIST || active) mark.value else when {
                        task != null -> TASK_BOX + task.value
                        marks.any { it.kind == Kind.SYNTAX && it.value == BULLET } -> BULLET
                        else -> mark.value
                    }
                    result += mark.copy(start = mark.start + offset, end = mark.end + offset, value = style)
                    if (!active && mark.kind == Kind.TASK) result += Mark(mark.start + offset, mark.end + offset, Kind.SYNTAX)
                }
            } else table = false
            offset = next
        }
        return result
    }

    private fun cached(row: Row): List<Mark> = cache.getOrPut(row) {
        if (cache.size >= 128) cache.remove(cache.keys.first())
        RowParser(row.source).parse(row.table, row.header)
    }
}

internal const val BULLET = 10
internal const val TASK_BOX = 11
internal const val KEEP_MARKER = 13

internal fun String.isTableDivider(): Boolean {
    if ('|' !in this || '-' !in this) return false
    return trim().removePrefix("|").removeSuffix("|").split('|').all { cell ->
        val dashes = cell.trim().removePrefix(":").removeSuffix(":")
        dashes.isNotEmpty() && dashes.all { it == '-' }
    }
}

internal class RowParser(private val line: String) {
    private val marks = ArrayList<Mark>()
    private val end = line.length

    private fun add(kind: Kind, start: Int, stop: Int, value: Int = 0) {
        if (start < stop) marks += Mark(start, stop, kind, value)
    }

    private fun skipSpace(start: Int): Int {
        var i = start
        while (i < end && line[i].isWhitespace()) i++
        return i
    }

    fun parse(table: Boolean, header: Boolean): List<Mark> {
        var i = skipSpace(0)
        if (line[i] == '>') {
            var depth = 0
            while (i < end && line[i] == '>') {
                depth++
                add(Kind.SYNTAX, i, skipSpace(i + 1))
                i = skipSpace(i + 1)
            }
            add(Kind.QUOTE, 0, end, depth.coerceAtMost(3))
            if (i == end) return marks
        }
        if (table) {
            add(Kind.TABLE, 0, end)
            if (line.isTableDivider()) {
                add(Kind.SYNTAX, 0, end)
                return marks
            }
            if (header) add(Kind.BOLD, 0, end)
            var cell = 0
            var shaded = line[i] != '|'
            for (p in i until end) {
                if (line[p] != '|' || line.getOrNull(p - 1) == '\\') continue
                if (shaded) add(Kind.CELL, cell, p)
                add(Kind.SYNTAX, p, p + 1, KEEP_MARKER)
                cell = p + 1
                shaded = !shaded
            }
            if (shaded) add(Kind.CELL, cell, end)
        } else if (line[i] == '#') {
            var j = i + 1
            while (j < end && line[j] == '#') j++
            if (j - i <= 6 && (j == end || line[j].isWhitespace())) {
                add(Kind.HEADING, i, end, j - i)
                add(Kind.SYNTAX, i, skipSpace(j))
                val last = line.indexOfLast { !it.isWhitespace() } + 1
                var tail = last
                while (tail > j && line[tail - 1] == '#') tail--
                if (tail in (skipSpace(j) + 1) until last && line[tail - 1].isWhitespace()) add(Kind.SYNTAX, tail - 1, last)
                i = skipSpace(j)
            }
        } else {
            val first = line[i]
            if (first in "-*_" && line.all { it == first || it.isWhitespace() } && line.count { it == first } >= 3) {
                add(Kind.RULE, 0, end)
                add(Kind.SYNTAX, i, end)
                return marks
            }
            var j = i
            while (j < end && j - i < 9 && line[j] in '0'..'9') j++
            val ordered = j > i && j < end && line[j] in ".)"
            if ((first in "-*+" || ordered) && j + 1 < end && line[j + 1].isWhitespace()) {
                val content = skipSpace(j + 1)
                val task = content + 2 < end && line[content] == '[' && line[content + 1] in " xX" &&
                    line[content + 2] == ']' && (content + 3 == end || line[content + 3].isWhitespace())
                add(Kind.LIST, 0, end, if (task) 5 else (j - i + 2).coerceAtMost(6))
                if (ordered && !task) add(Kind.SYNTAX, i, j + 1, KEEP_MARKER)
                else add(Kind.SYNTAX, i, j + 1, BULLET)
                add(Kind.BOLD, i, if (ordered) j else j + 1)
                i = content
                if (task) {
                    val checked = line[i + 1] != ' '
                    add(Kind.TASK, i, i + 3, if (checked) 1 else 0)
                    i = skipSpace(i + 3)
                    if (checked) add(Kind.STRIKE, i, end)
                }
            }
        }
        return inline(i)
    }

    private data class Opener(val start: Int, val marker: Char, var width: Int)

    /** Delimiters are paired in source order. Code and destinations are opaque to emphasis. */
    fun inline(start: Int): List<Mark> {
        val open = ArrayDeque<Opener>()
        val brackets = ArrayDeque<Int>()
        var i = start
        while (i < end) {
            val c = line[i]
            when (c) {
                '\\' -> i += 2
                '`' -> {
                    val from = i++
                    while (i < end && line[i] == c) i++
                    val width = i - from
                    val close = line.indexOf(line.substring(from, i), i)
                    if (close > i) {
                        add(Kind.SYNTAX, from, i)
                        add(Kind.CODE, i, close)
                        add(Kind.SYNTAX, close, close + width)
                        i = close + width
                    }
                }
                '[' -> brackets.addLast(i++)
                ']' -> {
                    val from = brackets.removeLastOrNull()
                    val close = if (from != null && line.getOrNull(i + 1) == '(') destinations[i + 1] else -1
                    if (from != null && close >= 0) {
                        add(Kind.SYNTAX, if (line.getOrNull(from - 1) == '!') from - 1 else from, from + 1)
                        add(Kind.LINK, from + 1, i)
                        add(Kind.SYNTAX, i, close + 1)
                        i = close + 1
                    } else i++
                }
                '*', '_', '~' -> {
                    val from = i++
                    while (i < end && line[i] == c) i++
                    var width = i - from
                    if (width > 3 || c == '~' && width != 2) continue
                    val prev = line.getOrNull(from - 1)
                    val next = line.getOrNull(i)
                    if (c == '_' && prev?.isLetterOrDigit() == true && next?.isLetterOrDigit() == true) continue
                    if (prev != null && !prev.isWhitespace()) {
                        while (width > 0 && open.lastOrNull()?.marker == c) {
                            val token = open.last()
                            val count = minOf(width, token.width)
                            val left = token.start + token.width
                            val right = i - width
                            add(Kind.SYNTAX, left - count, left)
                            if (c == '~') add(Kind.STRIKE, left, right) else {
                                if (count >= 2) add(Kind.BOLD, left, right)
                                if (count % 2 == 1) add(Kind.ITALIC, left, right)
                            }
                            add(Kind.SYNTAX, right, right + count)
                            width -= count
                            token.width -= count
                            if (token.width == 0) open.removeLast()
                        }
                    }
                    if (width > 0 && next != null && !next.isWhitespace()) open.addLast(Opener(i - width, c, width))
                }
                else -> i++
            }
        }
        return marks
    }

    // Index once, even if the row contains a long series of unfinished links.
    private val destinations by lazy(LazyThreadSafetyMode.NONE) {
        val closing = IntArray(end) { -1 }
        val stack = ArrayDeque<Int>()
        var i = 0
        while (i < end) {
            when (line[i]) {
                '\\' -> i++
                '(' -> stack.addLast(i)
                ')' -> if (stack.isNotEmpty()) closing[stack.removeLast()] = i
            }
            i++
        }
        closing
    }
}
