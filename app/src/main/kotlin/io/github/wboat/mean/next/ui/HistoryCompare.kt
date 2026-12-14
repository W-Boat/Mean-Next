package io.github.wboat.mean.next.ui

import io.github.wboat.mean.next.store.Draft

/** The direction is always saved version -> current draft. Offsets belong to the indicated side. */
internal data class ParagraphChange(val added: Boolean, val number: Int, val range: IntRange, val excerpt: IntRange)

internal data class HistoryDiff(
    val sameText: Boolean,
    val sameInk: Boolean,
    val removed: Int = 0,
    val added: Int = 0,
    val changes: List<ParagraphChange> = emptyList(),
    val grouped: Boolean = false,
    val inkExcerpt: IntRange? = null,
)

private const val MAX_CHANGES = 64
private const val MAX_PARAGRAPHS = 4096
private const val MAX_CELLS = 1_000_000

// Blank lines are spacing. Keep indentation and trailing spaces in nonblank paragraphs.
private fun paragraphs(text: String, reverse: Boolean = false) = sequence {
    val step = if (reverse) -1 else 1
    var i = if (reverse) text.lastIndex else 0
    while (i in text.indices) {
        val start = i
        var blank = true
        while (i in text.indices && text[i] != '\r' && text[i] != '\n') {
            if (!text[i].isWhitespace()) blank = false
            i += step
        }
        if (!blank) yield(if (reverse) i + 1..start else start until i)
        i += step
    }
}

private fun IntRange.size() = last - first + 1

// Keep the first edit visible even if it is at the end of a very long paragraph.
private fun excerptAround(text: String, range: IntRange, offset: Int): IntRange {
    var start = (offset - 48).coerceAtMost(range.last - 239).coerceAtLeast(range.first)
    var end = minOf(start + 240, range.last + 1)
    if (start > range.first && text[start].isLowSurrogate()) start--
    if (end <= range.last && text[end].isLowSurrogate()) end++
    return start until end
}

/** Strip equal ends before allocating any table. Large rewrites are reported as one
 * replaced block, explicitly labelled in the UI. Neither case stores the book split into strings. */
internal fun compareHistory(version: Draft, current: Draft): HistoryDiff {
    require(version.id == current.id)
    val old = version.text
    val new = current.text
    val sameInk = version.ink == current.ink
    if (old == new) {
        if (sameInk) return HistoryDiff(true, true)
        var i = 0
        while (i < version.ink.size && i < current.ink.size && version.ink[i] == current.ink[i]) i++
        val left = version.ink.getOrNull(i)
        val right = current.ink.getOrNull(i)
        val offset = if (left != null && right != null && left.start == right.start) minOf(left.end, right.end)
            else minOf(left?.start ?: old.length, right?.start ?: old.length)
        return HistoryDiff(true, false, inkExcerpt = excerptAround(old, old.indices, offset))
    }

    fun matches(a: IntRange, b: IntRange) = a.size() == b.size() && old.regionMatches(a.first, new, b.first, a.size())
    val left = paragraphs(old).iterator()
    val right = paragraphs(new).iterator()
    var a = left.nextOrNull()
    var b = right.nextOrNull()
    var common = 0
    while (a != null && b != null && matches(a, b)) {
        common++
        a = left.nextOrNull()
        b = right.nextOrNull()
    }
    var oldEnd = old.length
    var newEnd = new.length
    if (a != null && b != null) {
        val x = paragraphs(old, reverse = true).iterator()
        val y = paragraphs(new, reverse = true).iterator()
        while (x.hasNext() && y.hasNext()) {
            val l = x.next()
            val r = y.next()
            if (l.first < a.first || r.first < b.first || !matches(l, r)) break
            oldEnd = l.first
            newEnd = r.first
        }
    }

    val before = ArrayList<IntRange>()
    val after = ArrayList<IntRange>()
    fun collect(first: IntRange?, rest: Iterator<IntRange>, end: Int, into: MutableList<IntRange>): Int {
        var line = first
        var count = 0
        while (line != null && line.first < end) {
            if (count++ < MAX_PARAGRAPHS) into.add(line)
            line = rest.nextOrNull()
        }
        return count
    }
    val n = collect(a, left, oldEnd, before)
    val m = collect(b, right, newEnd, after)
    val changes = mutableListOf<ParagraphChange>()
    var remainingOld = MAX_CHANGES
    var remainingNew = MAX_CHANGES
    fun reserveBothSides(removed: Int, added: Int) {
        remainingOld = MAX_CHANGES - minOf(MAX_CHANGES / 2, added)
        remainingNew = MAX_CHANGES - minOf(MAX_CHANGES / 2, removed)
    }
    fun record(added: Boolean, index: Int, offset: Int = 0) {
        if (added) {
            if (remainingNew == 0) return
            remainingNew--
        } else {
            if (remainingOld == 0) return
            remainingOld--
        }
        val line = if (added) after[index] else before[index]
        val excerpt = excerptAround(if (added) new else old, line, line.first + offset)
        changes.add(ParagraphChange(added, common + index + 1, line, excerpt))
    }
    fun firstEdit(i: Int, j: Int): Int {
        val x = before.getOrNull(i) ?: return 0
        val y = after.getOrNull(j) ?: return 0
        var skip = 0
        while (skip < minOf(x.size(), y.size()) && old[x.first + skip] == new[y.first + skip]) skip++
        return skip
    }
    val cells = (n + 1L) * (m + 1L)
    val comparisons = minOf(before.sumOf { it.size().toLong() } * m, after.sumOf { it.size().toLong() } * n)
    if (n == 0 || m == 0 || n > MAX_PARAGRAPHS || m > MAX_PARAGRAPHS || cells > MAX_CELLS || comparisons > 64_000_000L) {
        reserveBothSides(n, m)
        repeat(minOf(n, remainingOld)) { record(false, it, firstEdit(it, it)) }
        repeat(minOf(m, remainingNew)) { record(true, it, firstEdit(it, it)) }
        return HistoryDiff(false, sameInk, n, m, changes, grouped = n > 0 && m > 0)
    }

    // LCS over paragraph identities, never characters. Hashes only reject candidates.
    fun hashes(text: String, lines: List<IntRange>) = IntArray(lines.size) { index ->
        var hash = 0
        for (offset in lines[index]) hash = 31 * hash + text[offset].code
        hash
    }
    val oldHash = hashes(old, before)
    val newHash = hashes(new, after)
    val width = m + 1
    val lengths = IntArray(cells.toInt())
    for (i in n - 1 downTo 0) for (j in m - 1 downTo 0) {
        val at = i * width + j
        lengths[at] = if (oldHash[i] == newHash[j] && matches(before[i], after[j])) lengths[at + width + 1] + 1
            else maxOf(lengths[at + width], lengths[at + 1])
    }
    var i = 0
    var j = 0
    var previousEdit = 0
    reserveBothSides(n - lengths[0], m - lengths[0])
    while ((i < n || j < m) && changes.size < MAX_CHANGES) {
        val at = i * width + j
        when {
            i < n && lengths[at] == lengths[at + width] -> {
                previousEdit = firstEdit(i, j)
                record(false, i++, previousEdit)
            }
            j < m && lengths[at] == lengths[at + 1] -> {
                record(true, j++, previousEdit)
                previousEdit = 0
            }
            else -> { i++; j++; previousEdit = 0 }
        }
    }
    return HistoryDiff(false, sameInk, n - lengths[0], m - lengths[0], changes)
}

private fun Iterator<IntRange>.nextOrNull(): IntRange? = if (hasNext()) next() else null

// Bound each text layout, including a whole book pasted as one paragraph. Prefer line breaks.
internal fun previewSections(text: String): List<IntRange> = buildList {
    var start = 0
    while (start < text.length) {
        var end = start
        var lines = 0
        while (end < text.length && end - start < 1536) {
            if (text[end] == '\n' && (++lines == 64 || end - start >= 1024)) break
            end++
        }
        if (end < text.length && text[end].isLowSurrogate() && text[end - 1].isHighSurrogate()) end--
        val lineBreak = end < text.length && text[end] == '\n'
        val stripCR = lineBreak && text[end - 1] == '\r'
        add(start until (if (stripCR) end - 1 else end))
        start = if (lineBreak) end + 1 else end
    }
}
