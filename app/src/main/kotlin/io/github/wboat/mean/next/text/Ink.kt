package io.github.wboat.mean.next.text

import java.util.ArrayDeque

/** AI-authored UTF-16 units in [start, end). Human text is implicit. */
internal data class InkRange(val start: Int, val end: Int)

private fun MutableList<InkRange>.appendRange(range: InkRange) {
    val last = lastOrNull()
    if (last == null || last.end < range.start) add(range)
    else if (last.end < range.end) this[lastIndex] = InkRange(last.start, range.end)
}

/** Detach from caller-owned lists and keep complete characters at the two boundaries. */
internal fun List<InkRange>.normalizedInk(text: String): List<InkRange> {
    if (isEmpty() || text.isEmpty()) return emptyList()
    fun splits(i: Int) = i in 1 until text.length && text[i - 1].isHighSurrogate() && text[i].isLowSurrogate()
    return buildList {
        for (range in this@normalizedInk.sortedBy { it.start }) {
            val a = range.start.coerceAtLeast(0)
            val b = range.end.coerceAtMost(text.length)
            if (a < b) appendRange(InkRange(if (splits(a)) a - 1 else a, if (splits(b)) b + 1 else b))
        }
    }
}

internal fun List<InkRange>.firstAfter(offset: Int): Int {
    var low = 0
    var high = size
    while (low < high) {
        val mid = (low + high) ushr 1
        if (this[mid].end <= offset) low = mid + 1 else high = mid
    }
    return low
}

internal fun List<InkRange>.intersects(from: Int, to: Int): Boolean =
    from < to && (getOrNull(firstAfter(from))?.start ?: Int.MAX_VALUE) < to

/** Append only intersecting runs, translating the start of the slice to [destination]. */
internal fun MutableList<InkRange>.appendInk(source: List<InkRange>, from: Int, to: Int, destination: Int) {
    if (from >= to) return
    for (i in source.firstAfter(from) until source.size) {
        val r = source[i]
        if (r.start >= to) break
        val a = maxOf(r.start, from) - from + destination
        val b = minOf(r.end, to) - from + destination
        appendRange(if (a == r.start && b == r.end) r else InkRange(a, b))
    }
}

internal fun List<InkRange>.clippedInk(from: Int, to: Int): List<InkRange> =
    if (!intersects(from, to)) emptyList() else buildList { appendInk(this@clippedInk, from, to, 0) }

internal fun List<InkRange>.spliceInk(from: Int, to: Int, added: Int, replacement: List<InkRange>): List<InkRange> {
    if (replacement.isEmpty() && (isEmpty() || last().end <= from || (added == to - from && !intersects(from, to)))) {
        return this
    }
    return buildList {
        appendInk(this@spliceInk, 0, from, 0)
        appendInk(replacement, 0, added, from)
        appendInk(this@spliceInk, to, Int.MAX_VALUE, from + added)
    }
}

/** Commands may copy the selected content. Only compare the changed fragment, never the rest of the book. */
internal fun List<InkRange>.formattedInk(old: String, value: String, selection: Int): List<InkRange> {
    // Prefer the selected copy when the inner content is itself the wrapping symbol.
    val copy = if (selection >= 0 && value.startsWith(old, selection)) selection else value.indexOf(old)
    if (copy >= 0) return buildList { appendInk(this@formattedInk, 0, old.length, copy) }
    val inner = old.indexOf(value)
    if (inner >= 0) return clippedInk(inner, inner + value.length)

    if ('\n' in old && '\n' in value) movedParagraphs(old, value)?.let { return it }

    // Preserve matching runs across indentation, spacing and Markdown changes. A
    // substantive rewrite only keeps the unchanged ends, never a guessed middle.
    return buildList {
        var i = 0
        var j = 0
        while (i < old.length && j < value.length) {
            val start = i
            while (i < old.length && j < value.length && old[i] == value[j]) {
                if (old[i].isHighSurrogate() && old[i + 1] != value[j + 1]) break
                i++
                j++
            }
            appendInk(this@formattedInk, start, i, j - (i - start))
            if (i == old.length || j == value.length) break
            when {
                old[i].isDecoration() -> i++
                value[j].isDecoration() -> j++
                else -> {
                    val suffix = minOf(old.commonSuffixWith(value).length, old.length - i, value.length - j)
                    appendInk(this@formattedInk, old.length - suffix, old.length, value.length - suffix)
                    break
                }
            }
        }
    }
}

private fun Char.isDecoration() = isWhitespace() || this in "*_~`#>-+"

/** Stable occurrence order for duplicate lines. An explicit override can disambiguate identical paragraphs. */
private fun List<InkRange>.movedParagraphs(old: String, value: String): List<InkRange>? {
    val offsets = HashMap<String, ArrayDeque<Int>>()
    var at = 0
    for (line in old.splitToSequence('\n')) {
        offsets.getOrPut(line) { ArrayDeque() }.addLast(at)
        at += line.length + 1
    }
    val moved = buildList<InkRange> {
        var destination = 0
        for (line in value.splitToSequence('\n')) {
            val from = offsets[line]?.pollFirst() ?: return null
            appendInk(this@movedParagraphs, from, from + line.length, destination)
            destination += line.length + 1
        }
    }
    return if (offsets.values.all { it.isEmpty() }) moved else null
}
