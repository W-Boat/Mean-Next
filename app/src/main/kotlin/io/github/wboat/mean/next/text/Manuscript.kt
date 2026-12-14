package io.github.wboat.mean.next.text

import java.util.ArrayDeque

internal data class Target(val id: String, val revision: Long, val start: Int, val end: Int, val text: String)

internal data class Patch(val at: Int, val removed: Int, val inserted: String, val start: Int, val end: Int)

/** Half-open UTF-16 range in the original revision, before any change in this batch. */
internal data class TextChange(val start: Int, val end: Int, val value: String)

/** Confined to the editor thread. All offsets are UTF-16 offsets, like EditText's. */
internal class Manuscript(
    val id: String, initial: String, start: Int, end: Int, initialInk: List<InkRange> = emptyList(),
) {
    // Store only the inverse delta. The other side is still in the gap buffer until replay.
    private data class Edit(val inverse: Patch, val ink: List<InkRange>, val afterStart: Int, val afterEnd: Int)
    private enum class Group { TYPING, BACKSPACE, DELETE, COMPOSITION }

    private val body = GapBuffer(initial)
    private val blocks = TextBlocks(initial)
    private var frozen: FrozenText? = FrozenText(0L, listOf(initial))
    private var unpaired = countUnpaired(0, body.length)
    private val history = ArrayDeque<Edit>()
    private val future = ArrayDeque<Edit>()
    private var retained = 0
    private var composing = false
    private var group: Group? = null
    private var ranges = initialInk.normalizedInk(initial)

    var revision = 0L
        private set
    var start = start
        private set
    var end = end
        private set
    val ink: List<InkRange> get() = ranges
    val length: Int get() = body.length
    val canUndo: Boolean get() = history.isNotEmpty()
    val canRedo: Boolean get() = future.isNotEmpty()
    val hasCompleteUtf16: Boolean get() = unpaired == 0

    init {
        select(start, end)
    }

    /** Capture on the editor thread. Joining the immutable blocks can wait for the IO thread. */
    fun freeze(): FrozenText = frozen ?: blocks.freeze(revision).also { frozen = it }

    fun snapshot(): String = freeze().snapshot()

    private fun readText(from: Int, to: Int): String =
        if (from == 0 && to == length) snapshot() else body.slice(from, to)

    fun counts(punctuation: Boolean = true, englishWords: Boolean = false): WritingCounts =
        blocks.counts(minOf(start, end), maxOf(start, end), ink, punctuation, englishWords)

    private fun updateBody(at: Int, removed: Int, value: String) {
        body.replace(at, removed, value)
        blocks.changed(at, removed, value.length, length, body::slice)
        revision++
        frozen = null
    }

    fun containsInk(a: Int, b: Int): Boolean = ink.intersects(minOf(a, b), maxOf(a, b))

    /** Clip inwards so a bounded read never includes half a supplementary character. */
    fun slice(from: Int, to: Int): String {
        val a = from.coerceAtLeast(0)
        val b = to.coerceAtMost(length)
        if (a >= b) return ""
        val text = readText(if (splitsPair(a)) a + 1 else a, if (splitsPair(b)) b - 1 else b)
        return if (hasCompleteUtf16 || text.hasCompletePairs()) text else ""
    }

    /** Bounded by [limit] UTF-16 units, including in a manuscript without line breaks. */
    fun nearby(limit: Int = 400): String {
        if (limit <= 0 || !hasCompleteUtf16) return ""
        var to = end
        if (to > 0 && body[to - 1].isBreak() && (to == length || body[to].isBreak())) {
            to--
            if (to > 0 && body[to] == '\n' && body[to - 1] == '\r') to--
        }
        val floor = maxOf(0, to - limit)
        var from = to
        while (from > floor && !body[from - 1].isBreak()) from--
        return slice(from, to)
    }

    fun select(start: Int, end: Int) {
        val oldStart = this.start
        val oldEnd = this.end
        setSelection(start, end)
        // EditText echoes the caret after change(). An echo must not split a typing run.
        if (!composing && (oldStart != this.start || oldEnd != this.end)) boundary()
    }

    private fun setSelection(start: Int, end: Int) {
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
        return Target(id, revision, a, b, readText(a, b))
    }

    /** Keep active through the commit delta, then close on commit or focus loss. */
    fun composition(active: Boolean) {
        if (active != composing) boundary()
        composing = active
    }

    /** Call before and after a native paste/cut, even for a single character. */
    fun boundary() {
        group = null
    }

    /** Mirror the native delta verbatim, even when the IME edits one surrogate at a time. */
    fun change(at: Int, removed: Int, inserted: String) {
        require(at in 0..length && removed in 0..(length - at))
        val caret = at + inserted.length
        if (removed == inserted.length && body.matches(at, inserted)) {
            select(caret, caret)
            return
        }
        val kind = when {
            composing -> Group.COMPOSITION
            start != end || !hasCompleteUtf16 -> null
            removed == 0 && at == end && inserted.isTypedCharacter() -> Group.TYPING
            inserted.isNotEmpty() || removed > DELETE_CHUNK -> null
            splitsPair(at) || splitsPair(at + removed) || (at until at + removed).any { body[it].isBreak() } -> null
            at + removed == end -> Group.BACKSPACE
            at == end -> Group.DELETE
            else -> null
        }
        edit(at, removed, inserted, caret, caret, kind)
    }

    private fun edit(
        at: Int, removed: Int, value: String, a: Int, b: Int, kind: Group?,
        addedInk: List<InkRange> = emptyList(), inkOnly: Boolean = false, discardHistory: Boolean = false,
    ) {
        clear(future)
        val before = if (hasCompleteUtf16) 0 else countUnpaired(at, removed)
        // A native edit can replace just one half of an emoji. Include both halves in
        // the provenance change and its inverse, without altering the native delta.
        val from = if (splitsPair(at)) at - 1 else at
        val to = if (splitsPair(at + removed)) at + removed + 1 else at + removed
        val added = value.length + (to - from - removed)
        val undo = if (discardHistory) {
            clear(history)
            null
        } else buildInverse(from, to, added, kind)
        ranges = ink.spliceInk(from, to, added, addedInk)
        updateBody(at, removed, value)
        unpaired += countUnpaired(at, value.length) - before
        setSelection(a, b)
        // A cancelled composition or reinserted surrogate can restore the original.
        if (undo == null) {
            boundary()
            return
        }
        val (inverse, originalInk) = undo
        if (!inkOnly && inverse.removed == inverse.inserted.length && body.matches(inverse.at, inverse.inserted)) {
            ranges = ink.spliceInk(inverse.at, inverse.at + inverse.removed, inverse.removed, originalInk)
            blocks.invalidateInk(inverse.at, inverse.at + inverse.removed)
            boundary()
            return
        }
        push(history, Edit(inverse, originalInk, start, end))
        group = kind
    }

    /** Selection is absolute and directional. Explicit ink is relative to [value], including for moves. */
    fun replace(
        at: Int, until: Int, value: String, selectStart: Int, selectEnd: Int,
        inkOverride: List<InkRange>? = null,
    ): Patch? {
        if (composing || !hasCompleteUtf16 || at !in 0..length || until !in at..length ||
            splitsPair(at) || splitsPair(until) || !value.hasCompletePairs()
        ) return null
        val size = length - (until - at) + value.length
        if (selectStart !in 0..size || selectEnd !in 0..size) return null
        val same = until - at == value.length && body.matches(at, value)
        val replacement = when {
            inkOverride != null -> inkOverride.normalizedInk(value)
            same -> return null
            value.isEmpty() || !containsInk(at, until) -> emptyList()
            else -> ink.clippedInk(at, until).formattedInk(readText(at, until), value, minOf(selectStart, selectEnd) - at)
        }
        if (same && replacement == ink.clippedInk(at, until)) return null
        edit(at, until - at, value, selectStart, selectEnd, null, replacement, inkOnly = same)
        return Patch(at, until - at, value, start, end)
    }

    private data class Batch(val from: Int, val to: Int, val size: Int) {
        val oversized: Boolean get() = to - from > MAX_CHARS || size > MAX_CHARS
    }

    private fun unchanged(edit: TextChange) = edit.end - edit.start == edit.value.length &&
        body.matches(edit.start, edit.value)

    private fun batch(edits: List<TextChange>): Batch? {
        if (composing || !hasCompleteUtf16) return null
        var previous = 0
        var from = -1
        var to = 0
        var delta = 0L
        for (change in edits) {
            val (a, b, text) = change
            if (a !in previous..length || b !in a..length || splitsPair(a) || splitsPair(b) ||
                !text.hasCompletePairs()) return null
            previous = b
            if (unchanged(change)) continue
            if (from < 0) from = a
            to = b
            delta += text.length - (b - a)
        }
        if (from < 0 || length + delta > Int.MAX_VALUE) return null
        return Batch(from, to, (to - from + delta).toInt())
    }

    /** The native editor receives a single patch. Budget both its inverse and its redo. */
    fun exceedsUndoLimit(edits: List<TextChange>): Boolean = batch(edits)?.oversized == true

    /** Sorted, disjoint edits form one undo step. Validate the entire list before touching history. */
    fun applyChanges(edits: List<TextChange>): Patch? {
        val plan = batch(edits) ?: return null
        val (from, to, size) = plan
        val text = StringBuilder(size)
        val marks = mutableListOf<InkRange>()
        var cursor = from
        var anchor = start
        var caret = end
        for (change in edits) {
            if (unchanged(change)) continue
            val (a, b, value) = change
            marks.appendInk(ink, cursor, a, text.length)
            body.appendTo(text, cursor, a)
            // Map both directional endpoints in original coordinates. An insertion moves
            // a caret at its position forward, a selected replacement stays selected.
            fun map(original: Int, current: Int, lower: Boolean): Int = when {
                original < a -> current
                original >= b -> current + value.length - (b - a)
                original == a || lower -> from + text.length
                else -> from + text.length + value.length
            }
            anchor = map(start, anchor, start < end)
            caret = map(end, caret, end < start)
            text.append(value)
            cursor = b
        }
        val value = text.toString()
        if (size == to - from && body.matches(from, value)) return null
        edit(from, to - from, value, anchor, caret, null, marks, discardHistory = plan.oversized)
        return Patch(from, to - from, value, start, end)
    }

    fun adopt(target: Target, value: String): Patch? {
        val (key, version, a, b, original) = target
        if (!hasCompleteUtf16 || key != id || version != revision || a !in 0..length || b !in a..length ||
            splitsPair(a) || splitsPair(b) || b - a != original.length || !body.matches(a, original) ||
            value.isEmpty() || value == original || !value.hasCompletePairs()
        ) return null
        composition(false)
        val caret = a + value.length
        val separator = when {
            a != b -> 0
            value.startsWith("\r\n") -> 2
            value.first().isBreak() -> 1
            else -> 0
        }
        val adopted = if (separator < value.length) listOf(InkRange(separator, value.length)) else emptyList()
        edit(a, b - a, value, caret, caret, null, adopted)
        return Patch(a, b - a, value, start, end)
    }

    fun undo(): Patch? = replay(history, future)

    fun redo(): Patch? = replay(future, history)

    private fun replay(source: ArrayDeque<Edit>, destination: ArrayDeque<Edit>): Patch? {
        composition(false)
        boundary()
        if (source.isEmpty()) return null
        val (patch, originalInk, a, b) = pop(source)
        val until = patch.at + patch.removed
        if (hasCompleteUtf16 && patch.removed <= MAX_CHARS) {
            val text = readText(patch.at, until)
            val reverse = Patch(patch.at, patch.inserted.length, text, a, b)
            push(destination, Edit(reverse, ink.clippedInk(patch.at, until), patch.start, patch.end))
        } else {
            // A transient half-pair or an oversized paste cannot become a replay destination.
            clear(destination)
        }
        ranges = ink.spliceInk(patch.at, until, patch.inserted.length, originalInk)
        updateBody(patch.at, patch.removed, patch.inserted)
        unpaired = 0 // Every history entry starts from a complete UTF-16 state.
        setSelection(patch.start, patch.end)
        return patch
    }

    private fun pop(stack: ArrayDeque<Edit>) = stack.removeLast().also { retained -= it.inverse.inserted.length }

    private fun clear(stack: ArrayDeque<Edit>) {
        while (stack.isNotEmpty()) pop(stack)
    }

    private fun push(stack: ArrayDeque<Edit>, edit: Edit) {
        val cost = edit.inverse.inserted.length
        while (history.size + future.size >= MAX_EDITS || retained + cost > MAX_CHARS) {
            val oldest = if (stack.isNotEmpty()) stack else if (stack === history) future else history
            retained -= oldest.removeFirst().inverse.inserted.length
        }
        stack.addLast(edit)
        retained += cost
    }

    private fun buildInverse(at: Int, until: Int, added: Int, kind: Group?): Pair<Patch, List<InkRange>>? {
        // For overlapping IME replacements, keep the first selection and original middle.
        // Only newly covered text on either side needs to be copied from the buffer.
        val last = history.peekLast()?.inverse
        val previous = when {
            // Never make an intermediate half-pair an undo destination, even outside IME composition.
            !hasCompleteUtf16 -> if (canUndo) pop(history) else return null
            kind != null && kind == group && last != null && at <= last.at + last.removed && until >= last.at &&
                (kind == Group.COMPOSITION || last.inserted.length + (until - at) <= DELETE_CHUNK) -> pop(history)
            else -> null
        }
        val prior = previous?.inverse
        val left = prior?.at ?: at
        val right = left + (prior?.removed ?: 0)
        val from = minOf(at, left)
        val to = maxOf(until, right)
        val middle = prior?.inserted.orEmpty()
        val extra = (left - from) + (to - right)
        if (extra > MAX_CHARS - middle.length) {
            // Older patches cannot be applied across an edit we cannot undo.
            clear(history)
            return null
        }
        val old = when {
            prior == null -> readText(at, until)
            extra == 0 -> middle
            else -> body.slice(from, left) + middle + body.slice(right, to)
        }
        val replaced = (to - from) - (until - at) + added
        val originalInk = when {
            previous == null -> ink.clippedInk(from, to)
            extra == 0 -> previous.ink
            else -> buildList<InkRange> {
                appendInk(ink, from, left, 0)
                appendInk(previous.ink, 0, middle.length, left - from)
                appendInk(ink, right, to, left - from + middle.length)
            }
        }
        return Patch(from, replaced, old, prior?.start ?: start, prior?.end ?: end) to originalInk
    }

    private companion object {
        const val MAX_EDITS = 128
        const val MAX_CHARS = 256 * 1024
        // Bound repeated concatenation when a hardware delete key is held for a long time.
        const val DELETE_CHUNK = 1024
    }
}

private fun Char.isBreak() = this == '\n' || this == '\r' || this == '\u2028' || this == '\u2029'

private fun String.isTypedCharacter() = when (length) {
    1 -> !this[0].isBreak() && !this[0].isSurrogate()
    2 -> this[0].isHighSurrogate() && this[1].isLowSurrogate()
    else -> false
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
        else -> buildString(to - from) { appendTo(this, from, to) }
    }

    fun appendTo(target: StringBuilder, from: Int, to: Int) {
        if (from < gap) target.appendRange(chars, from, minOf(gap, to))
        if (to > gap) target.appendRange(chars, maxOf(gap, from) + space, to + space)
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
