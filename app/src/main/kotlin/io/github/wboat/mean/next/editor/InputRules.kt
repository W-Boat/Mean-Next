package io.github.wboat.mean.next.editor

import android.icu.text.BreakIterator
import io.github.wboat.mean.next.store.Preferences
import java.text.CharacterIterator
import java.util.Locale

/** One keystroke produces at most one replacement. Positions are directed UTF-16 offsets. */
internal data class InputChange(
    val at: Int, val until: Int, val value: String, val a: Int = at + value.length, val b: Int = a,
)

internal class InputRules(private val context: WakeContext) {
    private var pairs = false
    private var erasePairs = false
    private var exitQuotes = false
    private var indent = 0
    private var autoList = false
    private var comma = 0
    private var blankLine = false
    var markdown = false
        private set
    var tapEnd = false
        private set

    fun configure(p: Preferences, markdown: Boolean) {
        this.markdown = markdown
        pairs = p.pairs
        erasePairs = p.erasePairs
        exitQuotes = p.exitQuotes
        indent = p.indent
        autoList = p.autoList
        comma = p.comma
        blankLine = p.blankLine
        tapEnd = p.tapEnd
    }

    private val open = "“‘「『《（【"
    private val close = "”’」』》）】"

    fun type(text: CharSequence, a: Int, b: Int, key: Char): InputChange? {
        if (a !in 0..text.length || b !in 0..text.length) return null
        if (key == '\n') return if (a == b) enter(text, a) else null
        if (!pairs || key !in open && key !in close) return null
        val from = minOf(a, b)
        val to = maxOf(a, b)
        if (key in close) {
            if (from != to || text.getOrNull(from) != key || !context.canFormat(text, from, to)) return null
            return InputChange(from, from, "", from + 1)
        }
        if (from == to && !text.atEnd(to)) return null
        if (!context.canFormat(text, from, to)) return null
        val value = buildString(to - from + 2) {
            append(key)
            append(text, from, to)
            append(close[open.indexOf(key)])
        }
        return InputChange(from, to, value, a + 1, b + 1)
    }

    fun erase(text: CharSequence, at: Int): InputChange? {
        if (at !in 1..text.length) return null
        val left = text[at - 1]
        if (erasePairs && left in open && text.getOrNull(at) == close[open.indexOf(left)] &&
            context.canFormat(text, at - 1, at - 1)) return InputChange(at - 1, at + 1, "")
        if ((indent != 0 || markdown) && left.isIndent()) {
            var start = at - 1
            while (start > 0 && text[start - 1].isIndent()) start--
            if (start == 0 || text[start - 1] == '\n') {
                if (at - start > 1) return InputChange(start, at, "")
            }
        }
        // Preserve native backspace grouping for ordinary one-unit deletions.
        val breaks = characters
        breaks.setText(BufferIterator(text))
        val from = breaks.preceding(at)
        if (from == BreakIterator.DONE) return null
        val until = breaks.following(from)
        return if (until > from + 1) InputChange(from, until, "") else null
    }

    private val characters by lazy { BreakIterator.getCharacterInstance(Locale.ROOT) }

    private fun enter(text: CharSequence, at: Int): InputChange? {
        var start = at
        while (start > 0 && text[start - 1] != '\n') start--
        var content = start
        while (content < at && text[content].isIndent()) content++
        val leading = text.subSequence(start, content).toString()
        val code = context.inFence(text, at) || leading.startsWith('\t') || leading.startsWith("    ") ||
            text.regionMatches(content, "```", 0, 3) || text.regionMatches(content, "~~~", 0, 3)
        if (code) return if (markdown && leading.isNotEmpty()) InputChange(at, at, "\n$leading") else null
        if (!context.canFormat(text, at, at)) return null
        if (markdown || autoList) continuation(text, start, content, at)?.let { return it }
        var end = at
        if (exitQuotes) {
            while (end < text.length && text[end] in "”’」』") {
                val opener = open[close.indexOf(text[end])]
                var i = at - 1
                while (i >= start && text[i] != opener && text[i] != text[end]) i--
                if (i < start || text[i] != opener || (i + 1 until at).none { !text[it].isWhitespace() }) break
                end++
            }
            if (!text.atEnd(end)) end = at
        }
        val tail = text.atEnd(end)
        val period = tail && at > content && text[at - 1] == '，' && (comma == 2 || comma == 1 &&
            (content until at - 1).any { text[it] in '\u3400'..'\u9fff' })
        val next = when (indent) {
            1 -> leading
            2 -> "　　"
            else -> ""
        }
        val newline = if (blankLine && tail && content < at) "\n\n" else "\n"
        if (period) return InputChange(at - 1, end, "。" + text.subSequence(at, end) + newline + next)
        if (end == at && newline == "\n" && next.isEmpty()) return null
        return InputChange(end, end, newline + next)
    }

    /** Keep quote depth and list indentation. An empty item pops only its innermost marker. */
    private fun continuation(text: CharSequence, start: Int, content: Int, at: Int): InputChange? {
        var i = content
        var lastQuote = -1
        if (markdown) while (i < at && text[i] == '>') {
            lastQuote = i++
            while (i < at && text[i].isIndent()) i++
        }
        val marker = i
        val prefix = text.subSequence(start, marker).toString()
        val bullet = when {
            i < at && text[i] in "-*+•" -> text[i++].toString()
            i < at && text[i] in '0'..'9' -> {
                while (i < at && i - marker < 9 && text[i] in '0'..'9') i++
                if (i == at || text[i] !in ".)、") null else {
                    val n = text.subSequence(marker, i).toString()
                    (n.toInt() + 1).toString().padStart(n.length, '0') + text[i++]
                }
            }
            else -> null
        }
        if (bullet == null || i >= at || !text[i].isIndent()) {
            if (lastQuote < 0) return null
            return if (marker == at && text.atEnd(at)) InputChange(lastQuote, at, "")
            else InputChange(at, at, "\n$prefix")
        }
        while (i < at && text[i].isIndent()) i++
        val task = i + 3 <= at && text[i] == '[' && text[i + 1] in " xX" && text[i + 2] == ']' &&
            (i + 3 == at || text[i + 3].isIndent())
        if (task) {
            i += 3
            while (i < at && text[i].isIndent()) i++
        }
        if (i == at && text.atEnd(at)) return InputChange(marker, at, "")
        return InputChange(at, at, "\n$prefix$bullet " + if (task) "[ ] " else "")
    }

    private fun Char.isIndent() = this == ' ' || this == '\t' || this == '　'
    private fun CharSequence.atEnd(at: Int) = at == length || this[at] == '\n' || this[at] == '\r'
}

/** ICU can walk the live Editable without copying a long paragraph or splitting a ZWJ sequence. */
private class BufferIterator(private val text: CharSequence, private var pos: Int = 0) : CharacterIterator {
    override fun getBeginIndex() = 0
    override fun getEndIndex() = text.length
    override fun getIndex() = pos
    override fun current() = text.getOrNull(pos) ?: CharacterIterator.DONE
    override fun first() = setIndex(0)
    override fun last() = setIndex(maxOf(0, text.lastIndex))
    override fun next() = if (pos < text.length) setIndex(pos + 1) else CharacterIterator.DONE
    override fun previous() = if (pos > 0) setIndex(pos - 1) else CharacterIterator.DONE
    override fun setIndex(position: Int): Char {
        require(position in 0..text.length)
        pos = position
        return current()
    }
    public override fun clone(): Any = BufferIterator(text, pos)
}
