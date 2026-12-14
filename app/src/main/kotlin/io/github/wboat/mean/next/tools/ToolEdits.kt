package io.github.wboat.mean.next.tools

import io.github.wboat.mean.next.text.InkRange
import io.github.wboat.mean.next.text.Manuscript
import io.github.wboat.mean.next.text.appendInk
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** Native selection is directional. The two replacement bounds are always ordered. */
internal data class ToolEdit(
    val from: Int, val to: Int, val text: String, val anchor: Int, val caret: Int,
    val ink: List<InkRange>? = null,
    val stops: List<Int> = emptyList(),
)

internal const val SLOT = "\${_}"
internal const val DATE_EXAMPLE = "\${yyyy-MM-dd HH:mm}"

internal data class Fragment(val text: String, val stops: List<Int>)

/** Only expand authored template fragments. Never interpret the selected manuscript as a template. */
internal fun expandFragment(source: String, now: LocalDateTime): Fragment {
    val text = StringBuilder()
    val stops = mutableListOf<Int>()
    var from = 0
    // No file-level regex initialization on the Markdown key path. Treat incomplete
    // template syntax literally, including nested or unterminated placeholders.
    var search = 0
    while (true) {
        val start = source.indexOf("\${", search)
        if (start < 0) break
        search = start + 2
        var end = search
        while (end < source.length && end - search < 64 && source[end] !in "{}\r\n") end++
        if (end == search || source.getOrNull(end) != '}') continue
        text.append(source, from, start)
        val pattern = source.substring(search, end)
        val literal = source.substring(start, end + 1)
        when {
            literal == SLOT -> stops.add(text.length)
            pattern.any { it in "yuMdEHhms" } -> text.append(runCatching {
                now.format(DateTimeFormatter.ofPattern(pattern))
            }.getOrDefault(literal))
            else -> text.append(literal)
        }
        from = end + 1
        search = from
    }
    return Fragment(text.append(source, from, source.length).toString(), stops)
}

internal fun Manuscript.insert(key: ToolKey, now: LocalDateTime? = null): ToolEdit {
    val from = minOf(start, end)
    val to = maxOf(start, end)
    if (key.template) {
        val instant = now ?: LocalDateTime.now()
        val left = expandFragment(key.left, instant)
        val right = expandFragment(key.right, instant)
        val middle = if (key.wrap) slice(from, to) else ""
        val junction = from + left.text.length
        val stops = buildList {
            left.stops.forEach { add(from + it) }
            add(junction)
            right.stops.forEach { add(junction + middle.length + it) }
        }.distinct()
        val keepRange = key.wrap && stops.first() == junction
        return ToolEdit(from, to, left.text + middle + right.text,
            if (keepRange) start + left.text.length else stops.first(),
            if (keepRange) end + left.text.length else stops.first(),
            if (key.wrap) buildList { appendInk(ink, from, to, left.text.length) } else emptyList(),
            stops.drop(1))
    }
    val shift = key.left.length
    if (key.right.isEmpty()) return ToolEdit(from, to, key.left, from + shift, from + shift)
    return ToolEdit(from, to, key.left + slice(from, to) + key.right, start + shift, end + shift,
        buildList { appendInk(ink, from, to, shift) })
}

private fun Char.breaksLine() = this == '\n' || this == '\r' || this == '\u2028' || this == '\u2029'

private fun CharSequence.beforeBreak(at: Int) =
    if (at >= 2 && this[at - 2] == '\r' && this[at - 1] == '\n') at - 2 else at - 1

private fun CharSequence.afterBreak(at: Int) =
    if (this[at] == '\r' && getOrNull(at + 1) == '\n') at + 2 else at + 1

private fun CharSequence.paragraphStart(at: Int): Int {
    var i = at
    if (i > 0 && this[i - 1] == '\r' && getOrNull(i) == '\n') i--
    while (i > 0 && !this[i - 1].breaksLine()) i--
    return i
}

private fun CharSequence.paragraphEnd(at: Int): Int {
    var i = at
    if (i > 0 && this[i - 1] == '\r' && getOrNull(i) == '\n') i--
    while (i < length && !this[i].breaksLine()) i++
    return i
}

/** Scan the native Editable around the selection only. A half-open selection ending at
 * the beginning of the next paragraph does not own that next paragraph. */
internal class Paragraphs(private val body: CharSequence, private val m: Manuscript) {
    private val low = minOf(m.start, m.end)
    private val high = maxOf(m.start, m.end)
    val start = body.paragraphStart(low)
    val end = if (high > low && body[high - 1].breaksLine() && body.paragraphStart(high) == high)
        body.beforeBreak(high) else body.paragraphEnd(high)

    fun delete(): ToolEdit {
        val from = if (end == body.length && start > 0) body.beforeBreak(start) else start
        val to = if (end == body.length) end else body.afterBreak(end)
        return ToolEdit(from, to, "", from, from)
    }

    fun move(up: Boolean): ToolEdit? {
        if (up && start == 0 || !up && end == body.length) return null
        // Keep the separator in the middle, including when the last paragraph is empty.
        val leftEnd = if (up) body.beforeBreak(start) else end
        val rightStart = if (up) start else body.afterBreak(end)
        val from = if (up) body.paragraphStart(leftEnd) else start
        val to = if (up) end else body.paragraphEnd(rightStart)
        val value = m.slice(rightStart, to) + m.slice(leftEnd, rightStart) + m.slice(from, leftEnd)
        val moved = buildList<InkRange> {
            appendInk(m.ink, rightStart, to, 0)
            appendInk(m.ink, leftEnd, rightStart, to - rightStart)
            appendInk(m.ink, from, leftEnd, to - leftEnd)
        }
        val delta = if (up) from - start else to - end
        fun shift(at: Int) = at.coerceIn(start, end) + delta
        return ToolEdit(from, to, value, shift(m.start), shift(m.end), moved)
    }

    /** Prefix transformations keep each untouched run's exact provenance, including
     * repeated words and separators. Selected lines are one undo operation. */
    fun format(key: ToolKey): ToolEdit {
        val value = StringBuilder()
        val ink = mutableListOf<InkRange>()
        var a = m.start
        var b = m.end
        var line = start
        var number = 1
        while (true) {
            val last = body.paragraphEnd(line)
            val next = if (last == end) last else body.afterBreak(last)
            var keep = line
            val prefix = when (key.command) {
                Command.INDENT -> "　　"
                Command.OUTDENT -> {
                    if (keep < last && body[keep] == '\t') keep++
                    else while (keep < last && keep - line < 2 && body[keep].isWhitespace()) keep++
                    ""
                }
                Command.FORMAT -> {
                    while (keep < last && body[keep].isWhitespace()) keep++
                    if (keep == last) "" else "　　"
                }
                else -> when {
                    key.left.startsWith('#') -> {
                        var i = line
                        while (i < last && i - line < 6 && body[i] == '#') i++
                        if (i > line && i < last && body[i] == ' ') keep = i + 1
                        if (keep - line == key.left.length) "" else key.left
                    }
                    key.left == "1. " -> "${number++}. "
                    else -> key.left
                }
            }
            val delta = prefix.length - (keep - line)
            fun adjust(original: Int, current: Int): Int = if (original < line) current else
                current + delta + (keep - original).coerceAtLeast(0)
            a = adjust(m.start, a)
            b = adjust(m.end, b)
            value.append(prefix)
            ink.appendInk(m.ink, keep, next, value.length)
            value.append(body, keep, next)
            if (last == end) break
            line = next
        }
        return ToolEdit(start, end, value.toString(), a, b, ink)
    }
}

internal fun Manuscript.findMatch(query: String, backwards: Boolean): Int? {
    if (query.isEmpty() || query.length > length) return null
    val source = snapshot()
    val at = if (backwards) {
        val before = minOf(start, end) - query.length
        source.lastIndexOf(query, before).takeIf { it >= 0 } ?: source.lastIndexOf(query)
    } else {
        source.indexOf(query, maxOf(start, end)).takeIf { it >= 0 } ?: source.indexOf(query)
    }
    return at.takeIf { it >= 0 }
}
