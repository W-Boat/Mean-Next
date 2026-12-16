package io.github.wboat.mean.next.backup

import io.github.wboat.mean.next.store.*
import java.io.*
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

internal data class BackupItem(val id: String, val title: String, val length: Int, val versions: Int, val book: String)
internal data class RestoredPapers(val copies: Map<String, String>, val skipped: Int, val settings: Preferences?)

internal fun Notebook.backup(output: OutputStream, password: CharArray, history: Boolean, settings: Boolean) {
    val heads = list()
    require(heads.size <= PAPERS)
    val library = shelf()
    val ids = heads.mapTo(hashSetOf()) { it.id }
    seal(output, password) {
        writeLong(System.currentTimeMillis())
        writeBoolean(settings)
        if (settings) writing(preferences())
        catalog(library.copy(places = library.places.filterKeys { it in ids }))
        writeInt(heads.size)
        for (h in heads) {
            field(h.id.paperId())
            paper(load(h.id))
            val versions = if (history) versions(h.id) else emptyList()
            require(versions.size <= VERSIONS_PER_PAPER)
            writeInt(versions.size)
            for (v in versions) {
                writeLong(v.time); field(v.reason)
                paper(readVersion(h.id, v.key))
            }
        }
    }
}

private class Header(val time: Long, val prefs: Preferences?, val shelf: Shelf, val count: Int)
private fun DataInputStream.header() = Header(readLong().also { require(it >= 0) },
    if (readBoolean()) writing() else null, catalog(), count(PAPERS))

private fun DataInputStream.scan(header: Header, visit: (Draft, Int) -> Unit, version: (Draft, String, Long) -> Unit) {
    val seen = hashSetOf<String>()
    repeat(header.count) {
        val id = field().paperId()
        require(seen.add(id))
        val d = paper(id)
        val n = count(VERSIONS_PER_PAPER)
        visit(d, n)
        repeat(n) {
            val stamp = readLong().also { require(it in 0..253402300799999L) }
            val reason = field().also { require(it.length <= 80) }
            version(paper(id), reason, stamp)
        }
    }
    require(read() == -1 && seen.containsAll(header.shelf.places.keys))
}

/** Pin the exact ciphertext that passed the complete preview. No external URI is
 * reopened for restore, no plaintext is staged, and no file survives process death.
 * Only the catalog, the preview labels and a single draft need to fit in memory. */
internal class Backup private constructor(
    private val file: FileInputStream, private val password: CharArray, private val header: Header,
    val items: List<BackupItem>,
) : Closeable {
    val created get() = header.time
    val books get() = header.shelf.books
    val hasSettings get() = header.prefs != null
    private val taken = AtomicBoolean()
    private fun release() { password.fill('\u0000'); file.close() }
    override fun close() { if (taken.compareAndSet(false, true)) release() }

    companion object {
        fun inspect(cache: File, input: InputStream, password: CharArray): Backup {
            val path = File.createTempFile("mean-", ".sealed", cache)
            try {
                val file = path.inputStream()
                try {
                    path.outputStream().use { out ->
                        check(path.delete())
                        val block = ByteArray(65536)
                        var total = 0L
                        while (true) {
                            val size = input.read(block)
                            if (size < 0) break
                            total += size
                            require(size > 0 && total <= ARCHIVE_LIMIT)
                            out.write(block, 0, size)
                        }
                    }
                    val src = unseal(file, password)
                    val h = src.header()
                    val rows = ArrayList<BackupItem>(h.count)
                    src.scan(h, { d, n ->
                        val place = h.shelf.place(d.id)
                        val title = place.title.ifBlank { d.text.take(96).substringBefore('\n').trim() }
                        rows.add(BackupItem(d.id, title.take(96).dropLastWhile { it.isHighSurrogate() }.ifBlank { "无标题" }, d.text.length, n, place.book))
                    }, { _, _, _ -> })
                    return Backup(file, password.copyOf(), h, rows)
                } catch (t: Throwable) { file.close(); throw t }
            } finally { if (path.exists()) path.delete() }
        }
    }

    fun restore(target: Notebook, selected: Set<String>, history: Boolean, settings: Boolean,
                selectedBooks: Set<String> = books.mapTo(hashSetOf()) { it.id }): RestoredPapers {
        check(taken.compareAndSet(false, true))
        try {
            val ids = items.mapTo(hashSetOf()) { it.id }
            require(ids.containsAll(selected) && books.map { it.id }.containsAll(selectedBooks))
            require(selected.isNotEmpty() || selectedBooks.isNotEmpty() || settings && hasSettings)
            val now = target.shelf()
            val existing = target.list().mapTo(hashSetOf()) { it.id }
            fun fresh() = UUID.randomUUID().toString().also { require(existing.add(it)) }
            val copies = selected.associateWith { fresh() }
            val library = header.shelf
            val included = selected.mapTo(hashSetOf()) { library.place(it).book } + selectedBooks
            val bookIds = books.filter { it.id in included }.associate { it.id to fresh() }
            val volumeIds = mutableMapOf<Pair<String, String>, String>()
            val added = books.filter { it.id in bookIds }.map { b ->
                val volumes = b.volumes.map { v -> v.copy(id = fresh().also { volumeIds[b.id to v.id] = it }) }
                // A missing source must never become an unrestricted manual note.
                val notes = if (b.id !in selectedBooks) emptyList() else b.notes.filter {
                    it.source.isEmpty() || it.source in copies
                }.map { note ->
                    note.copy(id = fresh(), source = copies[note.source].orEmpty())
                }
                b.copy(id = bookIds.getValue(b.id), volumes = volumes, notes = notes, lastRead = copies[b.lastRead].orEmpty())
            }
            val places = selected.associate { id ->
                val p = library.place(id)
                copies.getValue(id) to p.copy(book = bookIds[p.book].orEmpty(), volume = volumeIds[p.book to p.volume].orEmpty(),
                    archived = p.archived || p.trashed > 0, trashed = 0)
            }
            val merged = now.copy(books = now.books + added, places = now.places + places)
            require(Shelf.decode(merged.encode()) == merged)
            file.channel.position(0)
            val src = unseal(file, password)
            val h = src.header()
            require(h.shelf == library && h.count == ids.size)
            // Register privacy first. Even an interrupted local write cannot expose a copy to AI.
            if (copies.isNotEmpty()) target.setPrivatePapers(target.privatePapers() + copies.values)
            var skipped = 0
            src.scan(h, { d, _ -> copies[d.id]?.let { target.save(d.copy(id = it)) } }, { d, why, time ->
                if (history) copies[d.id]?.let { if (!target.restoreVersion(d.copy(id = it), why, time)) skipped++ }
            })
            if (merged != now) target.saveShelf(merged)
            return RestoredPapers(copies, skipped, header.prefs.takeIf { settings })
        } finally { release() }
    }
}
