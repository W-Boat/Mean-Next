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
        if (markdown && pairs && key in "*_~`[]() ") return markdownKey(text, a, b, key)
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
        if (markdown && erasePairs && left in "*_~`[(" && !context.inFence(text, at)) {
            val right = when (left) { '[' -> ']'; '(' -> ')'; else -> left }
            if (text.getOrNull(at) == right && (left != '(' || text.getOrNull(at - 2) == ']')) {
                val double = left in "*_~" && text.getOrNull(at - 2) == left && text.getOrNull(at + 1) == left
                val width = if (double) 2 else 1
                if (context.canFormat(text, at - width, at - width)) return InputChange(at - width, at + width, "")
            }
        }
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

    private fun markdownKey(text: CharSequence, a: Int, b: Int, key: Char): InputChange? {
        val at = minOf(a, b)
        val end = maxOf(a, b)
        val left = text.getOrNull(at - 1)
        val right = text.getOrNull(at)
        if (left == '\\' || key == ' ' && left != '*' || key == '(' && left != ']') return null
        if (at != end) {
            if (key !in "*_~`[" || end - at > 16384 || (at until end).any { text[it] == '\n' } || !context.canFormat(text, at, end)) return null
            val open = when (key) { '*' -> "**"; '~' -> "~~"; else -> key.toString() }
            val close = if (key == '[') "]()" else open
            return InputChange(at, end, open + text.subSequence(at, end) + close, a + open.length, b + open.length)
        }
        if (key == ' ') {
            // A single star at line start may turn into a list, not empty emphasis.
            if (right != '*' || !text.atEnd(at + 1)) return null
            var start = at - 1
            while (start > 0 && text[start - 1] == ' ') start--
            if (start > 0 && text[start - 1] != '\n' || !context.canFormat(text, start, start)) return null
            return InputChange(at, at + 1, " ")
        }
        if (context.inFence(text, at)) return null
        if (key == right && key in "*_~`])") {
            if (key == '~' && at >= 2 && text.regionMatches(at - 2, "~~~~", 0, 4) && text.atEnd(at + 2) &&
                (at == 2 || text[at - 3] == '\n')) return InputChange(at, at + 2, "~")
            if (key in "*_" && left == key && text.getOrNull(at - 2) != key && text.atEnd(at + 1) &&
                !hasOpeningPair(text, at - 1, key) && context.canFormat(text, at, at)) {
                return InputChange(at, at, "$key$key", at + 1)
            }
            // Re-typing a closer moves the caret across it without adding a second copy.
            return InputChange(at, at, "", at + 1)
        }
        if (!text.atEnd(at) && right?.isWhitespace() != true && right !in listOf('。', '，', '！', '？', '”', '）')) return null
        if (key == ']' || key == ')' || key == '_' && left?.isAsciiIdentifier() == true) return null
        if (key == '*' && left?.isDigit() == true) return null
        if (key == '`' && left == '`') return null // after skipping the second tick, the third starts a fence
        if (key == '~' && (left != '~' || text.getOrNull(at - 2) == '~')) return null
        if (!context.canFormat(text, at, at)) return null
        val closing = when (key) { '[' -> "]"; '(' -> ")"; '~' -> "~~"; else -> key.toString() }
        return InputChange(at, at, "$key$closing", at + 1)
    }

    private fun Char.isAsciiIdentifier() = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'

    private fun hasOpeningPair(text: CharSequence, before: Int, key: Char): Boolean {
        var i = before - 1
        var odd = false
        while (i > 0 && text[i] != '\n') {
            if (text[i] == key && text[i - 1] == key) { odd = !odd; i-- }
            i--
        }
        return odd
    }

    private fun enter(text: CharSequence, at: Int): InputChange? {
        var start = at
        while (start > 0 && text[start - 1] != '\n') start--
        var content = start
        while (content < at && text[content].isIndent()) content++
        val leading = text.subSequence(start, content).toString()
        val fenced = context.inFence(text, at)
        if (markdown && pairs && !fenced && leading.length <= 3 && '\t' !in leading && at == text.length && at - content >= 3 &&
            text[content] in "`~") {
            var run = content
            while (run < at && text[run] == text[content]) run++
            if (run - content in 3..32 && (run until at).none { text[it] == '`' }) {
                val closing = text.subSequence(content, run)
                return InputChange(at, at, "\n$leading\n$leading$closing", at + 1 + leading.length)
            }
        }
        val code = fenced || leading.startsWith('\t') || leading.startsWith("    ") ||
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
