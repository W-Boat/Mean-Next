package io.github.wboat.mean.next.editor

/** Lazy prefix for a single Editable. Ordinary keystrokes only invalidate a position. */
internal class WakeContext {
    private var lineStart = 0
    private var fence = ' '
    private var fenceWidth = 0
    private val quotes = StringBuilder()

    fun invalidate(at: Int) {
        if (at >= lineStart) return
        lineStart = 0
        fenceWidth = 0
        quotes.clear()
    }

    fun canWake(text: CharSequence, start: Int, end: Int): Boolean {
        if (start !in 0..text.length || end !in 0..text.length) return false
        val at = minOf(start, end)
        if (at > 0) {
            val previous = text[at - 1]
            if (previous == '\\') return false
            if (start == end && !previous.isWhitespace()) {
                var i = at - 1
                while (i >= 0 && text[i] in "”’」』\"'）)") i--
                if (i < 0 || text[i] !in "。！？.!?…") return false
            }
        }
        return isProse(text, at)
    }

    /** Carry fenced blocks and unfinished dialogue across paragraphs. Inline markup is local. */
    fun isProse(text: CharSequence, at: Int): Boolean {
        if (at !in 0..text.length) return false
        invalidate(at)
        for (i in lineStart until at) {
            if (text[i] == '\n') {
                readLine(text, lineStart, i, quotes)
                lineStart = i + 1
            }
        }
        // Never cache the partial line. Typing can still turn its prefix into a fence.
        val savedWidth = fenceWidth
        val savedFence = fence
        val prose = readLine(text, lineStart, at, StringBuilder(quotes))
        fenceWidth = savedWidth
        fence = savedFence
        return prose
    }

    private fun readLine(text: CharSequence, start: Int, end: Int, closing: StringBuilder): Boolean {
        var i = start
        while (i < end && text[i].isWhitespace()) i++
        val first = if (i < end) text[i] else ' '
        if (first == '`' || first == '~') {
            var after = i + 1
            while (after < end && text[after] == first) after++
            val width = after - i
            if (width >= 3) {
                if (fenceWidth == 0) {
                    fence = first
                    fenceWidth = width
                } else if (first == fence && width >= fenceWidth && (after until end).all { text[it].isWhitespace() }) {
                    fenceWidth = 0
                }
                return false
            }
        }
        if (fenceWidth > 0 || first == '>' || first == '＞' || (start < end && text[start] == '\t')) return false

        var ticks = 0
        var destination = 0
        var link = false
        while (i < end) {
            val c = text[i]
            if (c == '`') {
                val from = i++
                while (i < end && text[i] == '`') i++
                if (ticks == 0) ticks = i - from else if (ticks == i - from) ticks = 0
                continue
            }
            if (ticks == 0) {
                when {
                    c == '\\' -> i++
                    c == '(' && (destination > 0 || i > start && text[i - 1] == ']') -> destination++
                    c == ')' && destination > 0 -> destination--
                    destination > 0 -> Unit
                    c.isWhitespace() || c in "，。！？；、" -> link = false
                    c == '.' && i > start && i + 1 < end && text[i - 1].isAsciiWord() && text[i + 1].isAsciiWord() -> link = true
                    c == '@' || c == ':' && i + 2 < end && text[i + 1] == '/' && text[i + 2] == '/' ||
                        (c == 'w' || c == 'W') && i + 4 <= end && text.regionMatches(i, "www.", 0, 4, true) -> link = true
                    c == '\'' && i > start && i + 1 < end && text[i - 1].isLetter() && text[i + 1].isLetter() -> Unit
                    closing.lastOrNull() == c -> closing.deleteAt(closing.lastIndex)
                    c == '“' -> closing.append('”')
                    c == '‘' -> closing.append('’')
                    c == '「' -> closing.append('」')
                    c == '『' -> closing.append('』')
                    c == '"' || c == '\'' -> closing.append(c)
                }
            }
            i++
        }
        return ticks == 0 && destination == 0 && !link && closing.isEmpty()
    }

    private fun Char.isAsciiWord() = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'
}
