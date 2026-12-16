package io.github.wboat.mean.next.store

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import io.github.wboat.mean.next.text.InkRange
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.security.KeyStore
import java.util.Arrays
import java.util.UUID
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal data class Draft(
    val id: String, val text: String, val start: Int, val end: Int, val updated: Long,
    val first: Int = 0, val offset: Int = 0,
    val ink: List<InkRange> = emptyList(),
    val format: Int = -1, // -1 inherits the paper preference, 0 is plain text, 1 is Markdown.
)

internal data class Head(val id: String, val title: String, val preview: String, val updated: Long)

internal data class Preferences(
    val endpoint: String = "https://api.openai.com/v1/",
    val model: String = "",
    val apiKey: String = "",
    val size: Float = 18f,
    val spacing: Float = 1.75f,
    val dark: Boolean = false,
    val breathe: Boolean = true,
    val motion: Boolean = true,
    val serif: Boolean = true,
    val offline: Boolean = false,
    val warm: Boolean = false,
    val gap: Int = 0,
    val strip: Boolean = true,
    val literalAt: Boolean = false,
    val mode: Int = 1,
    val pause: Int = 3,
    val automatic: Boolean = false,
    val learning: Boolean = false,
    val description: String = "",
    val person: String = "伙伴",
    val useMemory: Boolean = false,
    val markdown: Boolean = true,
    val literalHash: Boolean = false,
    val toolbar: String = "",
    val chatDelay: Int = 3,
    val pairs: Boolean = true,
    val erasePairs: Boolean = true,
    val exitQuotes: Boolean = true,
    val indent: Int = 1,
    val autoList: Boolean = false,
    val comma: Int = 0,
    val blankLine: Boolean = false,
    val tapEnd: Boolean = false,
    val rules: Int = 0,
    val ruleAlpha: Int = 15,
    val ruleShift: Int = 0,
    val spaces: Boolean = false,
    val markAi: Boolean = false,
    val centered: Boolean = false,
    val smooth: Boolean = false,
    val elastic: Boolean = false,
    val focus: Int = 0,
    val margin: Int = 0,
    val toolRows: Int = if (strip) 1 else 0,
    val shortcuts: Boolean = true,
    val count: Boolean = true,
    val punctuation: Boolean = true,
    val englishWords: Boolean = false,
    val copyGap: Boolean = false,
    val copyTrim: Boolean = false,
    val exportGap: Boolean = false,
    val exportTrim: Boolean = false,
) {
    override fun toString() = "Preferences(redacted)"

    fun validated() = apply {
        require(size in 14f..30f && spacing.isFinite() && spacing > 0)
        require(gap == 0 || gap == 8 || gap == 16)
        require(mode in 0..2)
        require(pause == 3 || pause == 8 || pause == 15)
        require(person.isNotBlank() && person.length <= 32 && description.length <= 500)
        require(toolbar.length <= 64_000)
        require(chatDelay == 3 || chatDelay == 8 || chatDelay == 15)
        require(indent in 0..2 && comma in 0..2 && rules in 0..2 && focus in 0..2 && toolRows in 0..2)
        require(ruleAlpha in 0..100 && ruleShift in -8..8)
        require(margin == 0 || margin == 16 || margin == 22 || margin == 28)
    }
}

/** Blocking operations. Use one serial IO queue for all access to the notebook. */
internal class Notebook(directory: File, keyProvider: (File) -> SecretKey) {
    constructor(context: Context) : this(File(context.noBackupFilesDir, "notebook"), ::androidKey)

    private val root by lazy { Files.createDirectories(directory.toPath()).toFile() }
    private val key by lazy { keyProvider(root) }

    // The encrypted header and body commit together. The body authenticates the exact
    // encrypted header, so even two revisions of the same draft cannot be spliced.
    fun save(draft: Draft) {
        val id = checkedId(draft.id)
        require(draft.format in -1..1 && draft.validPosition() && draft.validInk())
        val file = File(root, "$id.draft")
        if (file.present()) {
            val old = load(id)
            protectionReason(old.text, draft.text)?.let { protect(old, it) }
        }
        val record = encodeDraft(id, draft)
        write(file, record.prefix, record.body)
    }

    private data class Record(val prefix: ByteArray, val body: ByteArray)

    private fun encodeDraft(name: String, draft: Draft, metadata: JSONObject = JSONObject()): Record {
        val payload = draft.encodeBody()
        val lines = draft.text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.iterator()
        val first = if (lines.hasNext()) lines.next().trimStart('#').trimStart() else ""
        val title = first.prefix(40)
        val preview = when {
            title.length < first.length -> first.drop(title.length).trimStart()
            lines.hasNext() -> lines.next()
            else -> ""
        }
        metadata.put("title", title.ifEmpty { "未命名" }).put("preview", preview.prefix(100))
            .put("updated", draft.updated).put("start", draft.start).put("end", draft.end)
            .put("first", draft.first).put("offset", draft.offset).put("format", draft.format)
            .put("length", draft.text.length).put("bytes", payload.size)
        val header = seal("$name.head", metadata.toString().encodeToByteArray(throwOnInvalidSequence = true))
        val body = seal("$name.text", payload, header)
        return Record(ByteBuffer.allocate(4 + header.size).putInt(header.size).put(header).array(), body)
    }

    fun load(id: String): Draft = decodeDraft(checkedId(id))

    private fun decodeDraft(id: String, snapshot: Snapshot? = null): Draft = readDraft(id, snapshot) { metadata, header, input ->
        val name = snapshot?.name ?: id
        val (text, ink) = decodeBody(open("$name.text", input.readBytes(), header))
        if (metadata.number("length", text.length) != text.length) throw IOException("Invalid draft text length")
        val draft = Draft(
            id, text, metadata.getInt("start"), metadata.getInt("end"), metadata.getLong("updated"),
            metadata.optInt("first"), metadata.optInt("offset"), ink, metadata.number("format", -1),
        )
        if (draft.format !in -1..1) throw IOException("Invalid draft format")
        if (!draft.validPosition()) throw IOException("Invalid draft position")
        if (!draft.validInk()) throw IOException("Invalid draft ink")
        if (snapshot != null) return@readDraft draft
        val data = readableOrNull { position(id, draft.updated, header) } ?: return@readDraft draft
        draft.copy(start = data.int, end = data.int, first = data.int, offset = data.int)
            .takeIf { it.validPosition() } ?: draft
    }

    // A full save commits the position with the text. Only a later move needs a sidecar.
    // Match the authenticated header IV as well, in case two saves have the same timestamp.
    fun savePosition(id: String, updated: Long, start: Int, end: Int, first: Int, offset: Int) {
        readDraft(checkedId(id)) { metadata, header, _ ->
            if (metadata.getLong("updated") != updated) return@readDraft
            // 0.1 headers contain only a UTF-8 byte count. Recheck against the text on load.
            val length = metadata.optInt("length", metadata.getInt("bytes"))
            require(start in 0..length && end in 0..length && first in 0..length)
            position(id, updated, header) // Never overwrite a corrupt record.
            val bytes = ByteBuffer.allocate(POSITION_BYTES).putLong(updated).put(header, 0, IV_BYTES)
                .putInt(start).putInt(end).putInt(first).putInt(offset).array()
            val name = "$id.position"
            write(File(root, name), seal(name, bytes))
        }
    }

    private fun position(id: String, updated: Long, header: ByteArray): ByteBuffer? {
        val name = "$id.position"
        val file = File(root, name)
        if (!file.present()) return null
        if (file.length() != (POSITION_BYTES + OVERHEAD).toLong()) throw IOException("Invalid position length")
        val data = ByteBuffer.wrap(open(name, AtomicFile(file).readFully()))
        if (data.long != updated) return null
        for (i in 0 until IV_BYTES) if (data.get() != header[i]) return null
        return data
    }

    fun list(): List<Head> = scan(strict = true).first

    /** Returns readable headers and the number skipped. Body authentication happens on load/save. */
    fun index(): Pair<List<Head>, Int> = scan(strict = false)

    private fun scan(strict: Boolean): Pair<List<Head>, Int> {
        val names = root.entries().filter { it.endsWith(".draft") }
        // Resolve the key before handling individual files. A provider failure may itself be an IOException.
        if (!strict) key
        val heads = mutableListOf<Head>()
        var authFailure: AEADBadTagException? = null
        for (name in names) {
            try {
                val id = checkedId(name.removeSuffix(".draft"))
                val head = readDraft(id) { metadata, _, _ ->
                    Head(id, metadata.getString("title"), metadata.getString("preview"), metadata.getLong("updated"))
                }
                heads.add(head)
            } catch (failure: Exception) {
                if (strict) throw failure
                when (failure) {
                    is AEADBadTagException -> authFailure = failure
                    is IOException, is JSONException, is IllegalArgumentException -> Unit
                    else -> throw failure
                }
            }
        }
        // With no authenticated record, a wrong key is indistinguishable from damaged tags.
        if (heads.isEmpty() && authFailure != null) throw authFailure
        heads.sortWith(compareByDescending<Head> { it.updated }.thenBy { it.id })
        return heads to (names.size - heads.size)
    }

    private fun <T> readDraft(
        id: String, snapshot: Snapshot? = null, read: (JSONObject, ByteArray, DataInputStream) -> T,
    ): T = AtomicFile(snapshot?.file ?: File(root, "$id.draft")).openRead().use { stream ->
        val input = DataInputStream(stream)
        val size = input.readInt()
        if (size !in OVERHEAD..4096) throw IOException("Invalid draft header")
        val header = ByteArray(size).also { input.readFully(it) }
        val metadata = JSONObject(open("${snapshot?.name ?: id}.head", header).decodeToString())
        if (stream.channel.size() != 4L + size + metadata.getLong("bytes") + OVERHEAD) {
            throw IOException("Invalid draft length")
        }
        read(metadata, header, input)
    }

    private val history by lazy {
        key // Resolve the key before creating the first directory inside an empty notebook.
        Files.createDirectories(File(root, "history").toPath()).toFile()
    }

    private fun snapshots(): List<Snapshot> = history.entries().mapNotNull { filename ->
        if (!filename.endsWith(".version")) return@mapNotNull null
        val name = filename.removeSuffix(".version")
        if ('.' !in name) return@mapNotNull null
        readableOrNull { Snapshot(history, checkedId(name.substringBefore('.')), checkedId(name.substringAfter('.'))) }
    }

    private fun versions(id: String, files: List<Snapshot>): List<Version> = files.filter { it.id == id }
        .mapNotNull { snapshot ->
            readableOrNull {
                readDraft(id, snapshot) { data, _, _ ->
                    Version(snapshot.key, data.getString("title"), data.getLong("time"),
                        data.getString("reason"), data.getString("preview"))
                }
            }
        }.sortedByDescending { it.time }

    fun versions(id: String): List<Version> = versions(checkedId(id), snapshots())

    fun readVersion(id: String, key: String): Draft =
        decodeDraft(checkedId(id), Snapshot(history, id, checkedId(key)))

    fun protect(draft: Draft, reason: String) = storeVersion(draft, reason, checkpoint = false)

    /** Imports never evict a local recovery point, even for another book. */
    fun restoreVersion(draft: Draft, reason: String, time: Long): Boolean {
        val id = checkedId(draft.id)
        require(draft.format in -1..1 && draft.validPosition() && draft.validInk())
        val files = snapshots()
        if (files.count { it.id == id } >= VERSIONS_PER_PAPER || draft.text.length + draft.inkBytes() > HISTORY_BYTES) return false
        val target = Snapshot(history, id, UUID.randomUUID().toString())
        val record = encodeDraft(target.name, draft, JSONObject().put("reason", reason.prefix(80)).put("time", time))
        if (files.sumOf { it.file.length() } + record.prefix.size + record.body.size > HISTORY_BYTES) return false
        write(target.file, record.prefix, record.body)
        check(readVersion(id, target.key) == draft)
        return true
    }

    /** A bulk edit must wait for this exact revision to be recoverable, even for an empty paper. */
    fun checkpoint(draft: Draft) = storeVersion(draft, CHECKPOINT_REASON, checkpoint = true)

    private fun storeVersion(draft: Draft, reason: String, checkpoint: Boolean) {
        val id = checkedId(draft.id)
        require(draft.format in -1..1 && draft.validPosition() && draft.validInk())
        if (!checkpoint && draft.text.isEmpty()) return
        if (draft.text.length + draft.inkBytes() > HISTORY_BYTES) throw IOException("Snapshot exceeds history capacity")
        val files = snapshots()
        val last = versions(id, files).firstOrNull()
        val time = maxOf(System.currentTimeMillis(), (last?.time ?: 0L) + 1)
        val label = reason.prefix(80)
        var merge: String? = null
        val previous = last?.let { readableOrNull { readVersion(id, it.key) } }
        if (last != null && previous != null) {
            if (previous == draft && (!checkpoint || last.reason == label)) return
            // The editor may already have protected a more recent, unsaved revision before save() runs.
            val consecutive = last.reason == label && time - last.time <= 60_000 && previous.updated <= draft.updated
            if (!checkpoint && last.reason != CHECKPOINT_REASON && previous.format == draft.format && previous.ink == draft.ink) {
                if (previous.text == draft.text || (consecutive && similar(previous.text, draft.text))) merge = last.key
            }
        }
        val target = Snapshot(history, id, UUID.randomUUID().toString())
        val metadata = JSONObject().put("reason", label).put("time", time)
        val record = encodeDraft(target.name, draft, metadata)
        val retire = retirementPlan(files, id, merge, record.prefix.size.toLong() + record.body.size) {
            (it.id == id && it.key == merge) || readableOrNull { decodeDraft(it.id, it) } != null
        }
        // Never evict a prior copy to make room for a write which might fail.
        write(target.file, record.prefix, record.body)
        if (checkpoint && readVersion(id, target.key) != draft) throw IOException("Checkpoint verification failed")
        for (old in retire) Files.delete(old.file.toPath())
    }

    fun preferences(): Preferences {
        val data = JSONObject(readSetting("preferences") ?: return Preferences())
        val strip = data.flag("strip", true)
        val rows = data.number("toolRows", if (strip) 1 else 0)
        // Older writers accepted any positive finite size. Keep the rest of such a profile readable.
        val size = data.getDouble("size").toFloat()
        require(size.isFinite() && size > 0)
        return Preferences(
            endpoint = data.getString("endpoint"), model = data.getString("model"), apiKey = data.getString("apiKey"),
            size = if (data.has("toolRows")) size else size.coerceIn(14f, 30f), spacing = data.getDouble("spacing").toFloat(),
            dark = data.getBoolean("dark"), breathe = data.getBoolean("breathe"), motion = data.getBoolean("motion"),
            serif = data.getBoolean("serif"), offline = data.getBoolean("offline"),
            warm = data.flag("warm"), gap = data.number("gap", 0), strip = rows > 0,
            literalAt = data.flag("literalAt"), mode = data.number("mode", 1), pause = data.number("pause", 3),
            automatic = data.flag("automatic"), learning = data.flag("learning"),
            description = data.string("description", ""), person = data.string("person", "伙伴"),
            useMemory = data.flag("useMemory"),
            markdown = data.flag("markdown", true), literalHash = data.flag("literalHash"),
            toolbar = data.string("toolbar", ""), chatDelay = data.number("chatDelay", 3),
            pairs = data.flag("pairs", true), erasePairs = data.flag("erasePairs", true),
            exitQuotes = data.flag("exitQuotes", true), indent = data.number("indent", 1),
            autoList = data.flag("autoList"), comma = data.number("comma", 0),
            blankLine = data.flag("blankLine"), tapEnd = data.flag("tapEnd"),
            rules = data.number("rules", 0), ruleAlpha = data.number("ruleAlpha", 15),
            ruleShift = data.number("ruleShift", 0), spaces = data.flag("spaces"),
            markAi = data.flag("markAi"), centered = data.flag("centered"),
            smooth = data.flag("smooth"), elastic = data.flag("elastic"), focus = data.number("focus", 0),
            margin = data.number("margin", 0), toolRows = rows, shortcuts = data.flag("shortcuts", true),
            count = data.flag("count", true), punctuation = data.flag("punctuation", true),
            englishWords = data.flag("englishWords"), copyGap = data.flag("copyGap"),
            copyTrim = data.flag("copyTrim"), exportGap = data.flag("exportGap"), exportTrim = data.flag("exportTrim"),
        ).validated()
    }

    fun setPreferences(value: Preferences) {
        value.validated()
        preferences() // Refuse to replace unreadable settings, even if the UI has defaults.
        val data = JSONObject()
            .put("endpoint", value.endpoint).put("model", value.model).put("apiKey", value.apiKey)
            .put("size", value.size.toDouble()).put("spacing", value.spacing.toDouble())
            .put("dark", value.dark).put("breathe", value.breathe).put("motion", value.motion)
            .put("serif", value.serif).put("offline", value.offline)
            .put("warm", value.warm).put("gap", value.gap).put("strip", value.toolRows > 0)
            .put("literalAt", value.literalAt).put("mode", value.mode).put("pause", value.pause)
            .put("automatic", value.automatic).put("learning", value.learning)
            .put("description", value.description).put("person", value.person).put("useMemory", value.useMemory)
            .put("markdown", value.markdown).put("literalHash", value.literalHash)
            .put("toolbar", value.toolbar).put("chatDelay", value.chatDelay)
            .put("pairs", value.pairs).put("erasePairs", value.erasePairs).put("exitQuotes", value.exitQuotes)
            .put("indent", value.indent).put("autoList", value.autoList).put("comma", value.comma)
            .put("blankLine", value.blankLine).put("tapEnd", value.tapEnd)
            .put("rules", value.rules).put("ruleAlpha", value.ruleAlpha).put("ruleShift", value.ruleShift)
            .put("spaces", value.spaces).put("markAi", value.markAi).put("centered", value.centered)
            .put("smooth", value.smooth).put("elastic", value.elastic).put("focus", value.focus)
            .put("margin", value.margin).put("toolRows", value.toolRows).put("shortcuts", value.shortcuts)
            .put("count", value.count).put("punctuation", value.punctuation).put("englishWords", value.englishWords)
            .put("copyGap", value.copyGap).put("copyTrim", value.copyTrim)
            .put("exportGap", value.exportGap).put("exportTrim", value.exportTrim)
        writeSetting("preferences", data.toString())
    }

    fun saveMind(json: String) {
        JSONObject(json)
        loadMind()
        writeSetting("mind", json)
    }

    fun loadMind(): String? = readSetting("mind")?.also { JSONObject(it) }

    fun privatePapers(): Set<String> {
        val data = JSONArray(readSetting("private") ?: return emptySet())
        return buildSet { for (i in 0 until data.length()) add(checkedId(data.getString(i))) }
    }

    fun setPrivatePapers(ids: Set<String>) {
        privatePapers()
        val data = JSONArray()
        for (id in ids) data.put(checkedId(id))
        writeSetting("private", data.toString())
    }

    fun lastId(): String? = readSetting("last")?.let { checkedId(it) }

    fun setLastId(id: String) {
        lastId()
        writeSetting("last", checkedId(id))
    }

    internal fun readShelfRecord() = readSetting("shelf-v1")
    internal fun writeShelfRecord(value: String) = writeSetting("shelf-v1", value)

    internal fun eraseDraft(id: String) {
        checkedId(id)
        if (lastId() == id) AtomicFile(File(root, "last")).delete()
        for (snapshot in snapshots().filter { it.id == id }) {
            AtomicFile(snapshot.file).delete()
            check(!snapshot.file.present())
        }
        for (suffix in listOf("position", "draft")) {
            val file = File(root, "$id.$suffix")
            AtomicFile(file).delete()
            check(!file.present())
        }
    }

    private fun readSetting(name: String): String? {
        val file = File(root, name)
        if (!file.present()) return null
        return open(name, AtomicFile(file).readFully()).decodeToString(throwOnInvalidSequence = true)
    }

    private fun writeSetting(name: String, value: String) {
        write(File(root, name), seal(name, value.encodeToByteArray(throwOnInvalidSequence = true)))
    }

    private fun seal(name: String, bytes: ByteArray, header: ByteArray? = null): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD("notebook/1/$name".encodeToByteArray())
        if (header != null) cipher.updateAAD(header)
        val iv = cipher.iv
        check(iv.size == IV_BYTES)
        return iv + cipher.doFinal(bytes)
    }

    private fun open(name: String, bytes: ByteArray, header: ByteArray? = null): ByteArray {
        if (bytes.size < OVERHEAD) throw IOException("Incomplete encrypted record")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, IV_BYTES))
        cipher.updateAAD("notebook/1/$name".encodeToByteArray())
        if (header != null) cipher.updateAAD(header)
        return cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES)
    }
}

private const val CHECKPOINT_REASON = "批量修改前"
private const val IV_BYTES = 12
private const val OVERHEAD = IV_BYTES + 16
private const val POSITION_BYTES = 8 + IV_BYTES + 4 * 4

// Legacy bodies are strict UTF-8, where 0xff can never occur. Marked bodies contain
// 0xff, a big-endian count, UTF-16 [start, end) Int pairs, then the original UTF-8.
// All fields share the same GCM tag. The header still only needs the total byte count.
private const val INK_MARKER: Byte = -1
private const val INK_PREFIX = 1 + Int.SIZE_BYTES
private const val RANGE_BYTES = 2 * Int.SIZE_BYTES

private fun Draft.inkBytes(): Long = if (ink.isEmpty()) 0L else INK_PREFIX + ink.size.toLong() * RANGE_BYTES

private fun Draft.encodeBody(): ByteArray {
    val utf8 = text.encodeToByteArray(throwOnInvalidSequence = true)
    if (ink.isEmpty()) return utf8
    val size = inkBytes() + utf8.size
    if (size > Int.MAX_VALUE - OVERHEAD) throw IOException("Draft too large")
    val body = ByteBuffer.allocate(size.toInt()).put(INK_MARKER).putInt(ink.size)
    for (range in ink) body.putInt(range.start).putInt(range.end)
    return body.put(utf8).array()
}

private fun decodeBody(bytes: ByteArray): Pair<String, List<InkRange>> {
    if (bytes.firstOrNull() != INK_MARKER) return bytes.decodeToString(throwOnInvalidSequence = true) to emptyList()
    if (bytes.size < INK_PREFIX) throw IOException("Incomplete draft ink")
    val body = ByteBuffer.wrap(bytes, 1, bytes.size - 1)
    val count = body.int
    if (count !in 1..(body.remaining() / RANGE_BYTES)) throw IOException("Invalid draft ink count")
    val text = bytes.decodeToString(startIndex = INK_PREFIX + count * RANGE_BYTES, throwOnInvalidSequence = true)
    if (count > text.length) throw IOException("Too many draft ink ranges")
    return text to List(count) { InkRange(body.int, body.int) }
}

private fun Draft.validInk(): Boolean {
    var previousEnd = 0
    for ((start, end) in ink) {
        if (start < previousEnd || end <= start || end > text.length) return false
        if (text[start].isLowSurrogate() || (end < text.length && text[end].isLowSurrogate())) return false
        previousEnd = end
    }
    return true
}

private fun Draft.validPosition() = start in 0..text.length && end in 0..text.length && first in 0..text.length

private inline fun <T> readableOrNull(read: () -> T): T? = try {
    read()
} catch (failure: Exception) {
    when (failure) {
        is AEADBadTagException, is IOException, is JSONException, is IllegalArgumentException -> null
        else -> throw failure
    }
}

// Missing fields are legacy defaults. An unexpected type must never turn on network access or learning.
private fun JSONObject.flag(name: String, fallback: Boolean = false): Boolean =
    if (!has(name)) fallback else get(name) as? Boolean ?: throw JSONException(name)

private fun JSONObject.number(name: String, fallback: Int): Int =
    if (!has(name)) fallback else get(name) as? Int ?: throw JSONException(name)

private fun JSONObject.string(name: String, fallback: String): String =
    if (!has(name)) fallback else get(name) as? String ?: throw JSONException(name)

private fun androidKey(root: File): SecretKey {
    val alias = "io.github.wboat.mean.next.notebook.v1"
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    if (store.containsAlias(alias)) return store.getKey(alias, null) as SecretKey
    if (root.entries().isNotEmpty()) throw IOException("Notebook key unavailable")
    val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setKeySize(256)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .build()
    return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        .apply { init(spec) }.generateKey()
}

private fun checkedId(id: String): String = id.also { require(UUID.fromString(it).toString() == it) }
private fun String.prefix(limit: Int) = take(limit).dropLastWhile { it.isHighSurrogate() }
private fun File.entries() = list() ?: throw IOException("Cannot list notebook")
private fun File.present() = !Files.notExists(toPath())

private fun write(file: File, prefix: ByteArray, body: ByteArray = byteArrayOf()) {
    val atomic = AtomicFile(file)
    val output = atomic.startWrite()
    try {
        output.write(prefix)
        output.write(body)
        output.fd.sync()
        atomic.finishWrite(output)
    } catch (failure: Throwable) {
        atomic.failWrite(output)
        throw failure
    }
    // AtomicFile can log a failed rename without throwing. Check the actual destination,
    // without openRead() cleaning up the staging file after a failed rename.
    verifyCommit(file, prefix, body)
}

internal fun verifyCommit(file: File, prefix: ByteArray, body: ByteArray) {
    DataInputStream(file.inputStream()).use { input ->
        val buffer = ByteArray(8192)
        for (expected in arrayOf(prefix, body)) {
            var offset = 0
            while (offset < expected.size) {
                val count = minOf(buffer.size, expected.size - offset)
                input.readFully(buffer, 0, count)
                if (!Arrays.equals(buffer, 0, count, expected, offset, offset + count)) {
                    throw IOException("Notebook write did not commit")
                }
                offset += count
            }
        }
        if (input.read() != -1) throw IOException("Unexpected trailing notebook data")
    }
}
