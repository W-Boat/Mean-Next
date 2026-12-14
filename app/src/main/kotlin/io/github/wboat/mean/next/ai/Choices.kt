package io.github.wboat.mean.next.ai

private val firstMarkers = listOf("1.", "1．", "1、", "1)", "1）", "(1)", "（1）")
private val embeddedMarker = Regex("""(?:^|\s)(?:[1-9](?:[、)）]|[.．](?![0-9]))|\([1-9]\)|（[1-9]）)""")

// Called only after successful completion in 备选 mode. Never salvage part of a response.
internal fun choices(text: String): List<String> {
    if (text.any { it == '\u2028' || it == '\u2029' }) return emptyList()
    val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.take(5).toList()
    if (lines.size !in 2..4) return emptyList()
    val first = firstMarkers.firstOrNull { lines.first().startsWith(it) } ?: return emptyList()
    return lines.mapIndexed { index, line ->
        val marker = first.replace('1', (index + 1).digitToChar())
        if (!line.startsWith(marker)) return emptyList()
        val body = line.substring(marker.length)
        if (body.isBlank() || (marker.last() in ".．" && body.first().isDigit()) ||
            embeddedMarker.containsMatchIn(body)
        ) return emptyList()
        body.trimStart()
    }
}
