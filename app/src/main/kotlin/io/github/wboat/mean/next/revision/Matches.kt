package io.github.wboat.mean.next.revision

import io.github.wboat.mean.next.text.TextChange

/** Half-open UTF-16 bounds captured before navigating away from the selection. */
internal data class Bounds(val start: Int, val end: Int) {
    init { require(start >= 0 && end >= start) }
    val empty get() = start == end
}

internal data class Search(val query: String, val caseSensitive: Boolean, val bounds: Bounds)

/** Keep primitive offsets, even for a match at every character. Only visible ranges are boxed. */
internal class Matches private constructor(private val offsets: IntArray, val size: Int) {
    fun start(i: Int) = offsets[2 * i]
    fun end(i: Int) = offsets[2 * i + 1]
    val ranges: List<IntRange> = object : AbstractList<IntRange>(), RandomAccess {
        override val size get() = this@Matches.size
        override fun get(index: Int): IntRange {
            if (index !in indices) throw IndexOutOfBoundsException()
            return start(index) until end(index)
        }
    }

    fun atOrAfter(position: Int): Int {
        if (size == 0) return -1
        var low = 0
        var high = size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (start(mid) < position) low = mid + 1 else high = mid
        }
        return if (low == size) 0 else low
    }

    fun replace(text: String, value: String, selected: Picks, check: () -> Unit = {}): List<TextChange> {
        val edits = ArrayList<TextChange>()
        for (i in 0 until size) {
            if (i % 2048 == 0) check()
            if (i !in selected) continue
            val a = start(i)
            val b = end(i)
            if (b - a != value.length || !text.regionMatches(a, value, 0, value.length)) {
                edits.add(TextChange(a, b, value))
            }
        }
        return edits
    }

    companion object {
        val None = Matches(IntArray(0), 0)

        /** Non-overlapping literal KMP. Treat CRLF as one newline without losing native offsets. */
        fun scan(text: String, search: Search, check: () -> Unit = {}): Matches {
            val (query, caseSensitive, bounds) = search
            require(bounds.end <= text.length)
            val from = if (text.splitsCrLf(bounds.start)) bounds.start + 1 else bounds.start
            val to = if (text.splitsCrLf(bounds.end)) bounds.end - 1 else bounds.end
            if (from >= to || query.isEmpty()) return None
            val needle = query.replace("\r\n", "\n").replace('\r', '\n')
            if (needle.length > to - from) return None
            fun same(a: Char, b: Char) = a.equals(b, ignoreCase = !caseSensitive)
            val failure = IntArray(needle.length)
            var matched = 0
            for (i in 1 until needle.length) {
                if (i % 4096 == 0) check()
                while (matched > 0 && !same(needle[matched], needle[i])) matched = failure[matched - 1]
                if (same(needle[matched], needle[i])) matched++
                failure[i] = matched
            }
            matched = 0
            val origins = if ('\n' in needle) IntArray(needle.length) else null
            var count = 0
            var offsets = IntArray(32)
            var pos = from
            var token = 0
            while (pos < to) {
                if (token % 4096 == 0) check()
                if (origins != null) origins[token % needle.length] = pos
                token++
                var c = text[pos++]
                if (c == '\r') {
                    if (pos < to && text[pos] == '\n') pos++
                    c = '\n'
                }
                while (matched > 0 && !same(needle[matched], c)) matched = failure[matched - 1]
                if (same(needle[matched], c)) matched++
                if (matched == needle.length) {
                    val start = origins?.get(token % needle.length) ?: (pos - matched)
                    if (!text.splitsPair(start) && !text.splitsPair(pos)) {
                        if (count * 2 == offsets.size) offsets = offsets.copyOf(offsets.size * 2)
                        offsets[count * 2] = start
                        offsets[count * 2 + 1] = pos
                        count++
                    }
                    matched = 0
                }
            }
            return if (count == 0) None else Matches(offsets, count)
        }
    }
}

/** All and none take constant space. Exceptions are snapshotted before leaving the UI thread. */
internal class Picks(private val all: Boolean, private val exceptions: Set<Int>) {
    operator fun contains(i: Int) = all != exceptions.contains(i)
    fun count(size: Int) = if (all) size - exceptions.size else exceptions.size
}

private fun String.splitsPair(at: Int) = at in 1 until length && this[at - 1].isHighSurrogate() && this[at].isLowSurrogate()
private fun String.splitsCrLf(at: Int) = at in 1 until length && this[at - 1] == '\r' && this[at] == '\n'

/** Bounded even on a single novel-length line or a very long replacement. */
internal fun String.excerpt(from: Int, to: Int, limit: Int = 48): String {
    val a = if (splitsPair(from)) from + 1 else from
    val b = if (splitsPair(to)) to - 1 else to
    if (a >= b) return ""
    if (b - a <= limit) return substring(a, b)
    val left = a + limit / 2
    val right = b - limit / 2
    return substring(a, if (splitsPair(left)) left - 1 else left) + "…" +
        substring(if (splitsPair(right)) right + 1 else right, b)
}
