package io.github.wboat.mean.next.ai

/** The wire header, card source and human-readable reply have separate lifetimes. */
internal class ReplyStream(private val style: String) {
    private val raw = StringBuilder()
    private val forced = style.takeIf { it == "HTML" || it == "A2UI" }
    private val detect = style == "自动" || forced != null
    var format: String? = null
        private set
    var intro = ""
        private set
    private var start = -1
    val receivingCard get() = start >= 0
    private var safeEnd = 0
    val preview get() = if (format == null) raw.substring(0, safeEnd) else ""
    val payload get() = if (start < 0) raw.toString() else raw.substring(start).trim()

    fun append(delta: String) {
        raw.append(delta)
        if (raw.length > MAX_REPLY) throw WriterFailure("回答超过长度限制，请分成几张卡片生成。")
        if (!detect || start >= 0 || safeEnd > 1536) {
            if (format == null) safeEnd = raw.length
            return
        }
        val head = raw.substring(0, minOf(raw.length, 2048))
        val offset = head.indexOfFirst { !it.isWhitespace() && it != '\uFEFF' }
        if (offset < 0) return
        val text = head.substring(offset)
        val marker = markers.firstOrNull { text.startsWith(it, true) }
        if (marker == null && markers.any { it.startsWith(text, true) }) return
        val after = marker?.length ?: 0
        val body = text.substring(after)
        val match = cardStart.find(body)
        val tagged = marker?.removeSurrounding("[[", "]]")
        if (match != null) {
            val token = match.value.trim().lowercase()
            format = forced ?: tagged ?: if (token.startsWith('<') || token == "```html") "HTML" else "A2UI"
            start = offset + after + match.range.first
            intro = body.take(match.range.first).trim().take(240)
            return
        }
        // A model can split any delimiter, including the first backtick or the opening brace.
        val visible = body.takeWhile { it !in "`<{[" }
        if (tagged != null || forced != null) {
            format = forced ?: tagged
            intro = visible.substringBefore('\n').trim().take(240)
        } else safeEnd = if (head.length >= 2048) raw.length else offset + visible.length
    }

    fun finish() {
        if (format == null) format = forced
        if (format != null && start < 0) throw WriterFailure("只收到说明，卡片内容未完整返回。请重新生成。")
    }

    companion object {
        private val markers = listOf("[[A2UI]]", "[[HTML]]")
        private val cardStart = Regex("""```(?:html|a2ui)\b|```jsonl?\s+(?=\[?\s*\{\s*"surfaceUpdate")|<!(?:doctype\s+html)\b|<(?:html|head|body|article|main|section|div|style|canvas|svg|h1|script|p|button|figure|header|form|meta|title|link)\b|(?:\[\s*)?\{\s*"surfaceUpdate"""", RegexOption.IGNORE_CASE)
    }
}
