package io.github.wboat.mean.next.store

import org.json.JSONArray
import org.json.JSONObject

internal data class Volume(val id: String, val name: String)
internal data class Note(val id: String, val kind: String, val text: String, val source: String = "")
internal data class Book(val id: String, val title: String, val volumes: List<Volume> = emptyList(), val notes: List<Note> = emptyList(), val lastRead: String = "")
internal data class Place(
    val book: String = "", val volume: String = "", val title: String = "", val order: Int = 0,
    val favorite: Boolean = false, val archived: Boolean = false, val trashed: Long = 0L,
    val bookmark: Int = -1, val progress: Int = 0,
)

/** Only references to manuscripts. Existing .draft records and their histories stay byte-for-byte intact. */
internal data class Shelf(
    val books: List<Book> = emptyList(), val places: Map<String, Place> = emptyMap(), val retention: Int = 30,
    val readSize: Int = 18, val readTheme: Int = 0, val edge: Boolean = true,
) {
    fun place(id: String) = places[id] ?: emptyPlace
    fun titled(head: Head): Head = place(head.id).title.takeIf(String::isNotBlank)?.let { head.copy(title = it) } ?: head
    fun chapters(book: String, heads: List<Head>): List<Head> {
        val order = books.find { it.id == book }?.volumes.orEmpty().mapIndexed { i, v -> v.id to i }.toMap()
        return heads.filter { place(it.id).let { p -> p.book == book && p.trashed == 0L } }
            .sortedWith(compareBy<Head> { order[place(it.id).volume] ?: -1 }.thenBy { place(it.id).order })
            .map(::titled)
    }

    fun encode(): String {
        val catalog = JSONArray()
        for (b in books) {
            val volumes = JSONArray()
            b.volumes.forEach { volumes.put(JSONArray().put(it.id).put(it.name)) }
            val notes = JSONArray()
            b.notes.forEach { notes.put(JSONArray().put(it.id).put(it.kind).put(it.text).put(it.source)) }
            catalog.put(JSONObject().put("id", b.id).put("title", b.title).put("volumes", volumes).put("notes", notes).put("lastRead", b.lastRead))
        }
        val index = JSONObject()
        for ((id, p) in places) index.put(id, JSONArray().put(p.book).put(p.volume).put(p.title).put(p.order)
            .put(p.favorite).put(p.archived).put(p.trashed).put(p.bookmark).put(p.progress))
        return JSONObject().put("v", 1).put("books", catalog).put("places", index).put("retention", retention)
            .put("size", readSize).put("theme", readTheme).put("edge", edge).toString()
    }

    companion object {
        private val emptyPlace = Place()
        private fun JSONArray.rows() = List(length()) { getJSONArray(it) }
        fun decode(value: String): Shelf {
            require(value.length <= 16_777_216)
            val root = JSONObject(value)
            require(root.getInt("v") == 1)
            val catalog = root.getJSONArray("books")
            val books = List(catalog.length()) { i ->
                val b = catalog.getJSONObject(i)
                val volumes = b.getJSONArray("volumes").rows().map { Volume(it.getString(0), it.getString(1)) }
                val notes = b.getJSONArray("notes").rows().map { Note(it.getString(0), it.getString(1), it.getString(2), it.getString(3)) }
                require(volumes.distinctBy { it.id }.size == volumes.size && notes.distinctBy { it.id }.size == notes.size)
                require(volumes.all { it.id.isNotBlank() && it.name.isNotBlank() })
                Book(b.getString("id"), b.getString("title"), volumes, notes, b.optString("lastRead", ""))
            }
            require(books.all { it.id.isNotBlank() && it.title.isNotBlank() } && books.distinctBy { it.id }.size == books.size)
            val index = root.getJSONObject("places")
            val places = index.keys().asSequence().associateWith { id ->
                val a = index.getJSONArray(id)
                Place(a.getString(0), a.getString(1), a.getString(2), a.getInt(3), a.get(4) as Boolean,
                    a.get(5) as Boolean, a.getLong(6), a.getInt(7), a.getInt(8)).also {
                    require(it.trashed >= 0 && it.bookmark >= -1 && it.progress >= 0)
                }
            }
            return Shelf(books, places, root.getInt("retention"), root.getInt("size"), root.getInt("theme"), root.optBoolean("edge", true))
                .also { require(it.readSize in 10..64 && it.retention in 0..3650) }
        }
    }
}

internal fun Notebook.shelf() = readShelfRecord()?.let(Shelf::decode) ?: Shelf()
internal fun Notebook.saveShelf(value: Shelf) {
    shelf() // A damaged or future version must never be overwritten with an empty catalog.
    val volumes = value.books.associate { b -> b.id to b.volumes.map { it.id }.toSet() }
    for ((id, p) in value.places) {
        require(java.util.UUID.fromString(id).toString() == id)
        require(p.book.isEmpty() || p.book in volumes)
        require(p.volume.isEmpty() || p.volume in volumes[p.book].orEmpty())
    }
    val record = value.encode()
    require(Shelf.decode(record) == value)
    writeShelfRecord(record)
}
internal fun Notebook.purge(id: String) {
    require(shelf().place(id).trashed > 0L)
    eraseDraft(id)
}
