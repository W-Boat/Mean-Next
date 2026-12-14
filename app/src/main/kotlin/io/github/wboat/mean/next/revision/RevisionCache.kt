package io.github.wboat.mean.next.revision

import io.github.wboat.mean.next.text.Manuscript
import io.github.wboat.mean.next.text.TextChange
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Confined to the Studio thread. A reopened document may have the same ID and revision. */
internal class RevisionCache {
    private var last: RevisionDocument? = null

    fun document(book: Manuscript, snapshot: () -> String): RevisionDocument {
        last?.let { if (it.current(book)) return it }
        return RevisionDocument(book, snapshot()).also { last = it }
    }
}

internal class RevisionDocument(private val owner: Manuscript, val text: String) {
    val revision = owner.revision
    val all = Bounds(0, text.length)
    fun current(book: Manuscript?) = owner === book && owner.revision == revision

    private var lastSearch: Search? = null
    private var result = Matches.None
    private var outlineMode: Boolean? = null
    private var headings = emptyList<Heading>()

    /** Cache one query, not each transient prefix typed into the field. */
    suspend fun find(search: Search): Matches {
        if (search == lastSearch) return result
        val matches = withContext(Dispatchers.Default) {
            Matches.scan(text, search) { ensureActive() }
        }
        if (current(owner)) {
            lastSearch = search
            result = matches
        }
        return matches
    }

    suspend fun headings(markdown: Boolean): List<Heading> {
        if (outlineMode == markdown) return headings
        val titles = withContext(Dispatchers.Default) {
            text.outline(markdown) { ensureActive() }
        }
        if (current(owner)) {
            headings = titles
            outlineMode = markdown
        }
        return titles
    }
}

internal class Preview(val edits: List<TextChange>, originalLength: Int) {
    private val span = if (edits.isEmpty()) 0 else edits.last().end - edits.first().start
    private val starts = LongArray(edits.size)
    private val length: Long
    val tooLarge get() = length > Int.MAX_VALUE
    val needsHistory: Boolean

    init {
        var delta = 0L
        edits.forEachIndexed { i, edit ->
            starts[i] = edit.start + delta
            delta += edit.value.length - (edit.end - edit.start)
        }
        length = originalLength + delta
        needsHistory = span > 262_144 || span + delta > 262_144
    }

    /** Read the final context, including adjacent edits, without materializing a potentially huge output. */
    fun context(source: String, index: Int, before: Boolean): String {
        val edge = starts[index] + if (before) 0 else edits[index].value.length
        val from = if (before) maxOf(0L, edge - 14) else edge
        val to = if (before) edge else minOf(length, edge + 14)
        return buildString {
            for (at in from until to) {
                // Multiple consecutive deletions can have identical projected starts. Use the last.
                var low = 0
                var high = starts.size
                while (low < high) {
                    val mid = (low + high) ushr 1
                    if (starts[mid] <= at) low = mid + 1 else high = mid
                }
                if (low == 0) append(source[at.toInt()]) else {
                    val edit = edits[low - 1]
                    val offset = at - starts[low - 1]
                    if (offset < edit.value.length) append(edit.value[offset.toInt()])
                    else append(source[(edit.end + offset - edit.value.length).toInt()])
                }
            }
        }.dropWhile { it.isLowSurrogate() }.dropLastWhile { it.isHighSurrogate() }
    }
}
