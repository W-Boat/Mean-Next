package io.github.wboat.mean.next.revision

import io.github.wboat.mean.next.markup.FenceState

internal data class Heading(val start: Int, val line: Int, val level: Int, val title: String)

/** Keep the original separators and scan from the start even for a selection inside a fence. */
internal inline fun String.walkLines(
    check: () -> Unit,
    visit: (line: String, start: Int, next: Int, number: Int, code: Boolean) -> Unit,
) {
    val fence = FenceState()
    var start = 0
    var number = 0
    while (start < length) {
        if (number % 256 == 0) check()
        var end = start
        val inside = fence.inside
        while (end < length && !this[end].lineBreak()) {
            if (end % 4096 == 0) check()
            fence.accept(this[end++])
        }
        val boundary = fence.finishLine()
        val next = when {
            end == length -> end
            this[end] == '\r' && getOrNull(end + 1) == '\n' -> end + 2
            else -> end + 1
        }
        visit(substring(start, end), start, next, ++number, inside || boundary)
        start = next
    }
}

internal fun Char.lineBreak() = this == '\n' || this == '\r' || this == '\u2028' || this == '\u2029'

private val chapter = Regex("^第[ \\t　]*[零〇○一二两三四五六七八九十百千万壹贰叁肆伍陆柒捌玖拾佰仟0-9０-９]+[ \\t　]*[卷部篇章节回幕集]")
private val special = Regex("^(序|自序|序言|序章|前言|引子|楔子|后记|尾声|终章|番外|附录)(?:$|[\\s　：:、·—]|[一二三四五六七八九十0-9])")
private val numbered = Regex("^(?:[一二三四五六七八九十百]+、|[（(][一二三四五六七八九十百]+[）)])")

internal fun String.chapterLevel(): Int {
    if (length > 120 || isNotEmpty() && last() in "。！？；") return 0
    val mark = chapter.find(this)?.value?.last()
    return when {
        mark == '卷' || mark == '部' || mark == '篇' -> 1
        mark == '节' -> 3
        mark != null -> 2
        special.containsMatchIn(this) -> 1
        numbered.containsMatchIn(this) && length <= 64 -> 2
        else -> 0
    }
}

internal fun String.indentedCode(): Boolean {
    var i = 0
    while (i < length && i < 4 && this[i] == ' ') i++
    return i == 4 || getOrNull(i) == '\t'
}

/** CommonMark setext underline immediately following the title. */
internal fun String.underlineLevel(at: Int): Int {
    var i = at
    while (i - at < 3 && getOrNull(i) == ' ') i++
    val mark = getOrNull(i) ?: return 0
    if (mark != '=' && mark != '-') return 0
    while (getOrNull(i) == mark) i++
    while (i < length && (this[i] == ' ' || this[i] == '\t')) i++
    return if (i < length && !this[i].lineBreak()) 0 else if (mark == '=') 1 else 2
}

internal fun String.outline(markdown: Boolean, check: () -> Unit = {}): List<Heading> = buildList {
    walkLines(check) { raw, start, next, number, code ->
        if (code || markdown && raw.indentedCode()) return@walkLines
        var title = raw.trim()
        if (title.isEmpty()) return@walkLines
        val underline = if (markdown && !title.startsWith('>') && '|' !in title) underlineLevel(next) else 0
        val level = when {
            markdown && title.startsWith('#') -> {
                var n = 1
                while (n < 7 && title.getOrNull(n) == '#') n++
                if (n > 6 || title.getOrNull(n)?.isWhitespace() != true) return@walkLines
                title = title.substring(n).trimStart()
                val plain = title.trimEnd('#')
                if (plain.lastOrNull()?.isWhitespace() == true || plain.isEmpty()) title = plain.trimEnd()
                n
            }
            underline > 0 -> underline
            else -> title.chapterLevel()
        }
        if (level > 0 && title.isNotEmpty()) add(Heading(start, number, level, title.excerpt(0, title.length, 100)))
    }
}
