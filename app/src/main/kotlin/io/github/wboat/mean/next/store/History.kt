package io.github.wboat.mean.next.store

import java.io.File
import java.io.IOException

internal data class Version(val key: String, val title: String, val time: Long, val reason: String, val preview: String)

internal data class Snapshot(val directory: File, val id: String, val key: String) {
    val name = "$id.$key"
    val file = File(directory, "$name.version")
}

internal const val VERSIONS_PER_PAPER = 12
internal const val HISTORY_BYTES = 32L * 1024 * 1024

/** Include damaged snapshots in the budget, but never recycle them. Work out whether
 * a complete commit is possible before touching either the history or the draft. */
internal fun retirementPlan(
    files: List<Snapshot>, id: String, merge: String?, incoming: Long, readable: (Snapshot) -> Boolean,
): List<Snapshot> {
    if (incoming > HISTORY_BYTES) throw IOException("Snapshot exceeds history capacity")
    var bytes = files.sumOf { it.file.length() } + incoming
    var count = files.count { it.id == id } + 1
    if (merge == null && count <= VERSIONS_PER_PAPER && bytes <= HISTORY_BYTES) return emptyList()

    val retire = linkedSetOf<Snapshot>()
    val oldest = files.map { it to it.file.lastModified() }.sortedBy { it.second }.map { it.first }
    fun removeIfReadable(item: Snapshot) {
        if (!readable(item)) return
        retire.add(item)
        bytes -= item.file.length()
        if (item.id == id) count--
    }
    val duplicate = files.firstOrNull { it.id == id && it.key == merge }
    if (duplicate != null) removeIfReadable(duplicate)
    for (item in oldest) {
        if (count <= VERSIONS_PER_PAPER) break
        if (item.id == id && item != duplicate) removeIfReadable(item)
    }
    for (item in oldest) {
        if (bytes <= HISTORY_BYTES) break
        if (item !in retire) removeIfReadable(item)
    }
    if (count > VERSIONS_PER_PAPER || bytes > HISTORY_BYTES) throw IOException("History capacity unavailable")
    return retire.toList()
}

// An ordinary insertion/deletion retains the whole shorter string around the edit.
// Treat a new body with just a shared heading marker or punctuation as a replacement.
internal fun protectionReason(old: String, new: String): String? {
    if (old.isEmpty()) return null
    if (new.isBlank()) return if (old == new) null else "清空前"
    val threshold = minOf(old.length, new.length) / 10
    return if (unchangedEnds(old, new, threshold + 1) <= threshold) "整篇替换前" else null
}

internal fun similar(a: String, b: String): Boolean {
    val size = maxOf(a.length, b.length)
    return size - unchangedEnds(a, b) <= minOf(16, size / 50)
}

private fun unchangedEnds(a: String, b: String, stopAt: Int = Int.MAX_VALUE): Int {
    val limit = minOf(a.length, b.length, stopAt)
    var start = 0
    while (start < limit && a[start] == b[start]) start++
    var end = 0
    while (start + end < limit && a[a.lastIndex - end] == b[b.lastIndex - end]) end++
    return start + end
}
