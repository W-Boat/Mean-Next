package io.github.wboat.mean.next.text

import java.text.BreakIterator
import java.util.Locale

/** Does not capture the mutable editor or its buffer. The first reader joins this revision once. */
internal class FrozenText(val revision: Long, parts: List<String>) {
    private val text by lazy {
        parts.singleOrNull() ?: buildString(parts.sumOf { it.length }) { for (part in parts) append(part) }
    }
    fun snapshot(): String = text
}

internal data class WritingCounts(val total: Int, val selected: Int, val ai: Int)

/** For one-off reads such as a saved history version. Live documents reuse their block index. */
internal fun writingCounts(
    text: String, ink: List<InkRange> = emptyList(), punctuation: Boolean = true, englishWords: Boolean = false,
): WritingCounts {
    val counts = Totals(punctuation, englishWords)
    counts.add(measure(BreakIterator.getCharacterInstance(Locale.ROOT), text, 0, ink.normalizedInk(text)))
    return WritingCounts(counts.total, 0, counts.ai)
}

/** Immutable text blocks end at grapheme boundaries. Only the editor thread accesses the index. */
internal class TextBlocks(initial: String) {
    private class Block(val text: String, var stats: Stats? = null)

    private val blocks = ArrayList<Block>()
    private val breaks = BreakIterator.getCharacterInstance(Locale.ROOT)

    init {
        changed(0, 0, initial.length, initial.length, initial::substring)
    }

    fun freeze(revision: Long) = FrozenText(revision, blocks.map { it.text })

    /** Start on the left of a seam, since a new combining mark can join the preceding base.
     * Stop once an old suffix boundary is a boundary again (flag pairs may shift several blocks). */
    fun changed(at: Int, removed: Int, added: Int, length: Int, slice: (Int, Int) -> String) {
        var first = 0
        var from = 0
        while (first < blocks.size && from + blocks[first].text.length < at) {
            from += blocks[first++].text.length
        }
        var next = first
        var until = from
        while (next < blocks.size && until <= at + removed) until += blocks[next++].text.length
        until += added - removed
        val replacement = ArrayList<Block>()
        while (from < until) {
            // Absorb a neighbour instead of accumulating tiny blocks after repeated deletions.
            while (next < blocks.size && until - from < TARGET / 2) until += blocks[next++].text.length
            val desired = if (until - from > TARGET + TARGET / 2) from + TARGET else until
            val text = readBlock(from, desired, length, slice)
            replacement.add(Block(text))
            from += text.length
            while (next < blocks.size && until < from) until += blocks[next++].text.length
        }
        blocks.subList(first, next).clear()
        blocks.addAll(first, replacement)
    }

    private fun readBlock(from: Int, desired: Int, length: Int, slice: (Int, Int) -> String): String {
        if (desired == length) return slice(from, length)
        var lookAhead = minOf(16, length - desired)
        while (true) {
            val window = slice(from, desired + lookAhead)
            breaks.setText(window)
            val edge = breaks.following(desired - from - 1)
            // The final boundary of a truncated window is tentative. A trailing high
            // surrogate may also hide an extending code point such as a skin tone.
            val complete = if (window.last().isHighSurrogate()) window.length - 1 else window.length
            if (edge < complete || desired + lookAhead == length) return window.substring(0, edge)
            lookAhead += minOf(lookAhead, length - desired - lookAhead)
        }
    }

    /** A cancelled composition can restore ink outside its final native delta. */
    fun invalidateInk(from: Int, to: Int) {
        var offset = 0
        for (block in blocks) {
            if (offset >= to) break
            offset += block.text.length
            if (offset > from) block.stats = null
        }
    }

    fun counts(from: Int, to: Int, ink: List<InkRange>, punctuation: Boolean, englishWords: Boolean): WritingCounts {
        val all = Totals(punctuation, englishWords)
        val selected = Totals(punctuation, englishWords)
        var offset = 0
        for (block in blocks) {
            val text = block.text
            val stats = block.stats ?: measure(breaks, text, offset, ink).also { block.stats = it }
            all.add(stats)
            val a = maxOf(0, from - offset)
            val b = minOf(text.length, to - offset)
            if (a < b) {
                // A partial selection scans at most two edge blocks, even for Select All.
                selected.add(if (a == 0 && b == text.length) stats
                    else measure(breaks, text.substring(a, b), 0, emptyList()))
            }
            offset += text.length
        }
        return WritingCounts(all.total, selected.total, all.ai)
    }

    private companion object { const val TARGET = 1024 }
}

private const val NO_WORD = 0
private const val PLAIN = 1
private const val BLUE = 2

/** A mixed word or grapheme counts once towards AI if any of it carries accepted ink. */
private class Stats {
    var total = 0
    var ai = 0
    var punctuation = 0
    var aiPunctuation = 0
    var joined = 0
    var aiJoined = 0
    var leadingWord = NO_WORD
    var trailingWord = NO_WORD
    var onlyLetters = true
}

private class Totals(private val punctuation: Boolean, private val englishWords: Boolean) {
    var total = 0
    var ai = 0
    private var tail = NO_WORD

    fun add(stats: Stats) {
        total += stats.total
        ai += stats.ai
        if (!punctuation) {
            total -= stats.punctuation
            ai -= stats.aiPunctuation
        }
        if (englishWords) {
            total -= stats.joined
            ai -= stats.aiJoined
            // Even a word longer than several blocks is one unit. Remember a blue
            // prefix across intervening plain blocks until a separator is reached.
            if (tail != NO_WORD && stats.leadingWord != NO_WORD) total--
            if (tail == BLUE && stats.leadingWord == BLUE) ai--
            tail = if (stats.onlyLetters && tail == BLUE) BLUE else stats.trailingWord
        }
    }
}

private fun measure(breaks: BreakIterator, text: String, offset: Int, ink: List<InkRange>): Stats {
    val stats = Stats()
    var range = ink.firstAfter(offset)
    breaks.setText(text)
    var at = breaks.first()
    while (at < text.length) {
        val end = breaks.next()
        while (range < ink.size && ink[range].end <= offset + at) range++
        val blue = range < ink.size && ink[range].start < offset + end
        val base = text[at]
        if (!base.isWhitespace() && base != '\u0085') {
            stats.total++
            if (blue) stats.ai++
            if (isPunctuation(text.codePointAt(at)) && text[end - 1] != '\u20E3') {
                stats.punctuation++
                if (blue) stats.aiPunctuation++
            }
        }
        if (base in 'A'..'Z' || base in 'a'..'z') {
            if (stats.trailingWord != NO_WORD) stats.joined++
            if (blue && stats.trailingWord == BLUE) stats.aiJoined++
            stats.trailingWord = if (blue || stats.trailingWord == BLUE) BLUE else PLAIN
            if (stats.onlyLetters) stats.leadingWord = stats.trailingWord
        } else {
            stats.onlyLetters = false
            stats.trailingWord = NO_WORD
        }
        at = end
    }
    return stats
}

private fun isPunctuation(codePoint: Int) = when (Character.getType(codePoint).toByte()) {
    Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION,
    Character.END_PUNCTUATION, Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION,
    Character.OTHER_PUNCTUATION -> true
    else -> false
}
