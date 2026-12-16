package io.github.wboat.mean.next.editor

/** Lazy prefix for a single Editable. Ordinary keystrokes only invalidate a position. */
internal class WakeContext {
    private var lineStart = 0
    // Only the current line uses these cursors. A replacement buffer may share
    // completed paragraphs but must prove its own partial prefix again.
    private var buffer: CharSequence? = null
    private var scanned = 0
    private var plainUntil = 0
    private var fence = ' '
    private var fenceWidth = 0
    private val quotes = StringBuilder()

    fun invalidate(at: Int) {
        if (at == 0) buffer = null
        if (at >= lineStart) {
            scanned = minOf(scanned, at)
            plainUntil = minOf(plainUntil, at)
            return
        }
        lineStart = 0
        scanned = 0
        plainUntil = 0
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

    /** A space, a fresh sheet or a word boundary in the middle of prose is not enough. */
    fun canAsk(text: CharSequence, start: Int, end: Int, markdown: Boolean = false, key: Char = '#'): Boolean {
        if (start !in 0..text.length || end !in 0..text.length) return false
        val from = minOf(start, end)
        val to = maxOf(start, end)
        if (from > 0 && text[from - 1] == '\\') return false
        if (from != to) {
            if ((from until to).none { text[it].isLetter() }) return false
            // Inspect each touched line, including the token around partial selections.
            var left = from
            while (left < to) {
                var right = left
                while (right < to && text[right] != '\n') right++
                if (!isProse(text, left) || !isProse(text, right) ||
                    !plainRange(text, left, right)
                ) return false
                left = right + 1
            }
            return true
        }
        if (from == 0 || from < text.length && text[from] != '\n') return false
        val emptyLine = text[from - 1] == '\n'
        if (markdown && key == '#' && emptyLine) return false
        val limit = if (emptyLine) from - 1 else from
        var line = limit
        while (line > 0 && text[line - 1] != '\n') line--
        if (line == limit || !isProse(text, limit) || !plainRange(text, line, limit)) return false
        var last = limit - 1
        while (last >= line && text[last] in "”’」』\"'）)") last--
        if (last < line) return false
        if (!emptyLine && text[last] !in "。！？.!?…") {
            if (from != text.length || !text[last].isLetter()) return false
            // C# and F# are language names even outside fenced blocks.
            if (text[last] in "CcFf" && (last == line || !text[last - 1].isLetterOrDigit())) return false
        }
        if (text[last] == '.' && last > line && text[last - 1].isDigit()) return false
        return (line..last).any { text[it].isLetter() }
    }

    private fun plainRange(text: CharSequence, start: Int, end: Int): Boolean {
        var line = start
        while (line > 0 && text[line - 1] != '\n') line--
        var first = line
        while (first < text.length && text[first] != '\n' && text[first].isWhitespace()) first++
        if (first < text.length && text[first] in ">＞#＃") return false
        if (text.regionMatches(line, "    ", 0, 4) || text.getOrNull(line) == '\t') return false
        var left = start
        while (left > line && !text[left - 1].isBoundary()) left--
        var right = end
        while (right < text.length && !text[right].isBoundary()) right++
        for (i in left until right) {
            val c = text[i]
            if (c in "#＃@＠`\\{}=<>" || c == '/' && i + 1 < right && text[i + 1] in "/*" ||
                c == ':' && text.regionMatches(i, "://", 0, 3) ||
                c == '.' && i > left && i + 1 < right && text[i - 1].isAsciiWord() && text[i + 1].isAsciiWord() ||
                c == ']' && text.getOrNull(i + 1) == '('
            ) return false
        }
        return true
    }

    private fun Char.isBoundary() = isWhitespace() || this in "，。！？；、"

    fun seek(text: CharSequence, at: Int): Int {
        invalidate(at)
        if (buffer !== text) {
            buffer = text
            scanned = lineStart
            plainUntil = lineStart
        }
        for (i in scanned until at) {
            val c = text[i]
            if (c == '\n') {
                readLine(text, lineStart, i, quotes)
                lineStart = i + 1
                plainUntil = lineStart
            } else if (i == plainUntil && (c in '\u3400'..'\u9fff' || c in "，。！？；、：　 ")) {
                // These units cannot open a link, quote, escape, code or fence.
                // Stop at the first ambiguous unit, including a partial URL.
                plainUntil++
            }
        }
        scanned = at
        return lineStart
    }

    fun inFence(text: CharSequence, at: Int): Boolean {
        seek(text, at)
        return fenceWidth > 0
    }

    /** A dialogue can take a nested punctuation pair, but cannot start an AI request. */
    fun canFormat(text: CharSequence, from: Int, to: Int): Boolean {
        if (!isProse(text, from, formatting = true)) return false
        if (from == to) return true
        var left = from
        while (left > 0 && !text[left - 1].isBoundary()) left--
        var right = to
        while (right < text.length && !text[right].isBoundary()) right++
        for (i in left until right) {
            if (text[i] in "`@\\" || text.regionMatches(i, "://", 0, 3) || text.regionMatches(i, "](", 0, 2) ||
                text[i] == '.' && i > 0 && i + 1 < text.length && text[i - 1].isAsciiWord() && text[i + 1].isAsciiWord() ||
                text[i] == '\n' && !isProse(text, i, formatting = true)
            ) return false
        }
        return isProse(text, to, formatting = true)
    }

    /** Carry fenced blocks and unfinished dialogue across paragraphs. Inline markup is local. */
    fun isProse(text: CharSequence, at: Int, formatting: Boolean = false): Boolean {
        if (at !in 0..text.length) return false
        seek(text, at)
        // Recheck line starts even when a previously plain prefix was cached.
        val savedWidth = fenceWidth
        val savedFence = fence
        val prose = readLine(text, lineStart, at, StringBuilder(quotes), formatting)
        fenceWidth = savedWidth
        fence = savedFence
        return prose
    }

    private fun readLine(text: CharSequence, start: Int, end: Int, closing: StringBuilder, formatting: Boolean = false): Boolean {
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
        if (fenceWidth > 0 || !formatting && (first == '>' || first == '＞') || (start < end && text[start] == '\t')) return false
        if (formatting && (text.regionMatches(start, "    ", 0, 4) || text.regionMatches(i, "//", 0, 2) ||
                text.regionMatches(i, "/*", 0, 2) || text.getOrNull(end - 1) == '\\')) return false

        var ticks = 0
        var destination = 0
        var link = false
        i = maxOf(i, plainUntil)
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
                    formatting && c in "{}=" -> return false
                    c.isWhitespace() || c in "，。！？；、" -> {
                        if (formatting && link && i == end - 1 && c == '，') return false
                        link = false
                    }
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
        return ticks == 0 && destination == 0 && !link && (formatting || closing.isEmpty())
    }

    private fun Char.isAsciiWord() = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'
}
