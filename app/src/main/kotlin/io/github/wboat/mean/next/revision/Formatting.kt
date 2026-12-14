package io.github.wboat.mean.next.revision

import io.github.wboat.mean.next.text.TextChange

internal enum class Indent { Keep, Two, Remove }

internal data class Rules(
    val indent: Indent = Indent.Keep,
    val trim: Boolean = true,
    val fold: Boolean = true,
    val gap: Boolean = false,
)

private fun Char.horizontal() = this == ' ' || this == '\t' || this == '　'
private fun Int.asciiWord() = this in 48..57 || this in 65..90 || this in 97..122
private fun Int.han() = Character.UnicodeScript.of(this) == Character.UnicodeScript.HAN

private fun String.blockSyntax(): Boolean {
    if (indentedCode()) return true
    val body = trimStart()
    if (body.isEmpty()) return false
    if (body.first() in "#><" || body.startsWith("[") && "]:" in body) return true
    if (body.first() in "-+*" && body.getOrNull(1)?.isWhitespace() == true) return true
    if (body.first() in "-=_*" && body.all { it == body.first() || it.isWhitespace() }) return true
    var i = 0
    while (i < body.length && body[i] in '0'..'9') i++
    return i in 1 until body.length && body[i] in ".)" && body.getOrNull(i + 1)?.isWhitespace() == true
}

private fun String.afterPair(at: Int, open: Char, close: Char): Int {
    var depth = 1
    var i = at + 1
    while (i < length) {
        when (this[i++]) {
            '\\' -> if (i < length) i++
            open -> depth++
            close -> if (--depth == 0) return i
        }
    }
    return length
}

/** Do not insert spaces inside inline code, link labels, destinations, autolinks or bare URLs. */
private class InlineCode {
    var ticks = 0
    fun gaps(line: String, check: () -> Unit, insert: (Int) -> Unit) {
        var i = 0
        while (i < line.length) {
            if (i % 4096 == 0) check()
            val c = line[i]
            when {
                c == '`' -> {
                    val start = i
                    while (i < line.length && line[i] == '`') i++
                    if (ticks == 0) ticks = i - start else if (ticks == i - start) ticks = 0
                }
                ticks != 0 -> i++
                c == '<' -> i = line.afterPair(i, '<', '>')
                c == '[' -> {
                    i = line.afterPair(i, '[', ']')
                    if (line.getOrNull(i) == '(') i = line.afterPair(i, '(', ')')
                }
                c == '\\' -> i += 2
                line.startsWith("https://", i, true) || line.startsWith("http://", i, true) ||
                    line.startsWith("www.", i, true) || line.startsWith("ftp://", i, true) -> {
                    while (i < line.length && !line[i].isWhitespace()) i++
                }
                else -> {
                    val current = line.codePointAt(i)
                    if (i > 0) {
                        val prev = line.codePointBefore(i)
                        if (prev.asciiWord() && current.han() || current.asciiWord() && prev.han()) insert(i)
                    }
                    i += Character.charCount(current)
                }
            }
        }
    }
}

/** Emit only changed whitespace in document order so untouched text keeps its authorship. */
internal fun String.formatEdits(
    markdown: Boolean, bounds: Bounds, rules: Rules, check: () -> Unit = {},
): List<TextChange> {
    require(bounds.end <= length)
    if (bounds.empty) return emptyList()
    val edits = ArrayList<TextChange>()
    val inline = InlineCode()
    var previousBlank = false
    walkLines(check) { line, start, next, _, code ->
        if (start >= bounds.end) return edits
        val end = start + line.length
        val blank = line.all { it.horizontal() }
        val repeated = previousBlank && blank
        previousBlank = blank && !code && start >= bounds.start
        if (code || blank) inline.ticks = 0
        if (code) return@walkLines
        if (blank) {
            if (start >= bounds.start && next <= bounds.end && repeated && rules.fold) {
                edits.add(TextChange(start, next, ""))
            } else if (rules.trim && line.isNotEmpty() && start >= bounds.start && end <= bounds.end) {
                edits.add(TextChange(start, end, ""))
            }
            return@walkLines
        }
        if ('|' in line || markdown && (line.blockSyntax() || underlineLevel(next) > 0)) return@walkLines
        if (start >= bounds.start && inline.ticks == 0 && rules.indent != Indent.Keep && line.trimStart().chapterLevel() == 0) {
            val first = line.indexOfFirst { !it.horizontal() }
            val prefix = if (rules.indent == Indent.Two) "　　" else ""
            if (start + first < bounds.end && (prefix.length != first || !line.startsWith(prefix))) {
                edits.add(TextChange(start, start + first, prefix))
            }
        }
        if (rules.gap || inline.ticks != 0 || '`' in line) {
            inline.gaps(line, check) { offset ->
                val at = start + offset
                if (rules.gap && at > bounds.start && at < bounds.end) edits.add(TextChange(at, at, " "))
            }
        }
        if (rules.trim && inline.ticks == 0 && end <= bounds.end && end > bounds.start &&
            !(markdown && (line.endsWith("  ") || line.trimEnd().endsWith('\\')))) {
            val keep = start + line.indexOfLast { !it.horizontal() } + 1
            if (keep < end && keep >= bounds.start) edits.add(TextChange(keep, end, ""))
        }
    }
    return edits
}
