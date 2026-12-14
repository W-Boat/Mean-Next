package io.github.wboat.mean.next.text

import java.util.ArrayDeque

internal data class Target(val id: String, val revision: Long, val start: Int, val end: Int, val text: String)

internal data class Patch(val at: Int, val removed: Int, val inserted: String, val start: Int, val end: Int)

/** Confined to the editor thread. All offsets are UTF-16 offsets, like EditText's. */
internal class Manuscript(val id: String, initial: String, start: Int, end: Int) {
    private val body = GapBuffer(initial)
    private var unpaired = countUnpaired(0, body.length)
    private val history = ArrayDeque<Patch>()
    private var retained = 0
    private var composing = false
    private var mergeNext = false

    var revision = 0L
        private set
    var start = start
        private set
    var end = end
        private set
    val length: Int get() = body.length
    val canUndo: Boolean get() = history.isNotEmpty()
    val hasCompleteUtf16: Boolean get() = unpaired == 0

    init {
        select(start, end)
    }

    fun snapshot(): String = body.slice(0, length)

    fun select(start: Int, end: Int) {
        val a = start.coerceIn(0, length)
        val b = end.coerceIn(0, length)
        // Expand a range outwards, but keep a caret collapsed before the pair.
        this.start = if (!splitsPair(a)) a else if (a > b) a + 1 else a - 1
        this.end = if (!splitsPair(b)) b else if (b > a) b + 1 else b - 1
    }

    private fun splitsPair(i: Int) = i in 1 until length &&
        body[i - 1].isHighSurrogate() && body[i].isLowSurrogate()

    // Only the changed units and their immediate neighbours can change pairing.
    private fun countUnpaired(at: Int, count: Int): Int {
        var total = 0
        for (i in maxOf(0, at - 1)..minOf(length - 1, at + count)) {
            val c = body[i]
            if (c.isHighSurrogate() && !splitsPair(i + 1)) total++
            if (c.isLowSurrogate() && !splitsPair(i)) total++
        }
        return total
    }

    fun target(): Target {
        val a = minOf(start, end)
        val b = maxOf(start, end)
        return Target(id, revision, a, b, body.slice(a, b))
    }

    /** Keep active through the commit delta, then close on commit or focus loss. */
    fun composition(active: Boolean) {
        composing = active
        if (!active) mergeNext = false
    }

    /** Mirror the native delta verbatim, even when the IME edits one surrogate at a time. */
    fun change(at: Int, removed: Int, inserted: String) {
        require(at in 0..length && removed in 0..(length - at))
        val caret = at + inserted.length
        if (removed != inserted.length || !body.matches(at, inserted)) {
            val incomplete = !hasCompleteUtf16
            val before = if (incomplete) countUnpaired(at, removed) else 0
            remember(at, at + removed, inserted.length)
            body.replace(at, removed, inserted)
            unpaired += countUnpaired(at, inserted.length) - before
            revision++
            // A cancelled composition or reinserted surrogate can restore the original.
            if ((mergeNext || incomplete) && canUndo) {
                val last = history.last
                if (last.removed == last.inserted.length && body.matches(last.at, last.inserted)) {
                    pop()
                    mergeNext = false
                }
            }
        }
        select(caret, caret)
    }

    fun adopt(target: Target, value: String): Patch? {
        val (key, version, a, b, original) = target
        if (!hasCompleteUtf16 || key != id || version != revision || a !in 0..length || b !in a..length ||
            splitsPair(a) || splitsPair(b) || b - a != original.length || !body.matches(a, original) ||
            value.isEmpty() || value == original || !value.hasCompletePairs()
        ) return null
        composition(false)
        change(a, b - a, value)
        return Patch(a, b - a, value, start, end)
    }

    fun undo(): Patch? {
        composition(false)
        if (!canUndo) return null
        val patch = pop()
        body.replace(patch.at, patch.removed, patch.inserted)
        unpaired = 0 // Every history entry starts from a complete UTF-16 state.
        revision++
        select(patch.start, patch.end)
        return patch
    }

    private fun pop(): Patch = history.removeLast().also { retained -= it.inserted.length }

    private fun remember(at: Int, until: Int, added: Int) {
        // For overlapping IME replacements, keep the first selection and original middle.
        // Only newly covered text on either side needs to be copied from the buffer.
        val prior = when {
            // Never make an intermediate half-pair an undo destination, even outside IME composition.
            !hasCompleteUtf16 -> if (canUndo) pop() else return
            mergeNext && at <= history.last.at + history.last.removed && until >= history.last.at -> pop()
            else -> null
        }
        val left = prior?.at ?: at
        val right = left + (prior?.removed ?: 0)
        val from = minOf(at, left)
        val to = maxOf(until, right)
        val middle = prior?.inserted.orEmpty()
        val extra = (left - from) + (to - right)
        if (extra > MAX_CHARS - middle.length) {
            // Older patches cannot be applied across an edit we cannot undo.
            history.clear()
            retained = 0
            mergeNext = false
            return
        }
        val old = when {
            prior == null -> body.slice(at, until)
            extra == 0 -> middle
            else -> body.slice(from, left) + middle + body.slice(right, to)
        }
        while (history.size >= MAX_EDITS || retained + old.length > MAX_CHARS) {
            retained -= history.removeFirst().inserted.length
        }
        val replaced = (to - from) - (until - at) + added
        history.addLast(Patch(from, replaced, old, prior?.start ?: start, prior?.end ?: end))
        retained += old.length
        mergeNext = composing
    }

    private companion object {
        const val MAX_EDITS = 128
        const val MAX_CHARS = 256 * 1024
    }
}

private fun String.hasCompletePairs(): Boolean {
    var i = 0
    while (i < length) {
        val c = this[i++]
        if (c.isLowSurrogate()) return false
        if (c.isHighSurrogate() && (i == length || !this[i++].isLowSurrogate())) return false
    }
    return true
}

/** Keep free space at the last edit, so continuing to type does not move the suffix. */
private class GapBuffer(initial: String) {
    private var chars = initial.toCharArray(CharArray(initial.length + 64))
    private var gap = initial.length
    private var space = chars.size - gap
    val length: Int get() = chars.size - space

    operator fun get(i: Int): Char = chars[if (i < gap) i else i + space]

    fun matches(at: Int, text: String): Boolean {
        for (i in text.indices) if (this[at + i] != text[i]) return false
        return true
    }

    fun slice(from: Int, to: Int): String = when {
        from == to -> ""
        to <= gap -> chars.concatToString(from, to)
        from >= gap -> chars.concatToString(from + space, to + space)
        else -> buildString(to - from) {
            appendRange(chars, from, gap)
            appendRange(chars, gap + space, to + space)
        }
    }

    fun replace(at: Int, removed: Int, value: String) {
        if (at < gap) chars.copyInto(chars, at + space, at, gap)
        if (at > gap) chars.copyInto(chars, gap, gap + space, at + space)
        space += removed
        if (space < value.length) {
            val larger = CharArray(maxOf(length + value.length, chars.size + chars.size / 2))
            chars.copyInto(larger, 0, 0, at)
            chars.copyInto(larger, larger.size - (length - at), at + space, chars.size)
            space += larger.size - chars.size
            chars = larger
        }
        value.toCharArray(chars, at)
        space -= value.length
        gap = at + value.length
    }
}
