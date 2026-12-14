package io.github.wboat.mean.next.store

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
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

internal data class Draft(val id: String, val text: String, val start: Int, val end: Int, val updated: Long)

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
) {
    override fun toString() = "Preferences(redacted)"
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
        require(draft.start in 0..draft.text.length && draft.end in 0..draft.text.length)
        val file = File(root, "$id.draft")
        if (file.present()) load(id)

        val text = draft.text.encodeToByteArray(throwOnInvalidSequence = true)
        val lines = draft.text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.iterator()
        val first = if (lines.hasNext()) lines.next().trimStart('#').trimStart() else ""
        val title = first.prefix(40)
        val preview = when {
            title.length < first.length -> first.drop(title.length).trimStart()
            lines.hasNext() -> lines.next()
            else -> ""
        }
        val metadata = JSONObject()
            .put("title", title.ifEmpty { "未命名" }).put("preview", preview.prefix(100))
            .put("updated", draft.updated).put("start", draft.start).put("end", draft.end)
            .put("bytes", text.size)
        val header = seal("$id.head", metadata.toString().encodeToByteArray())
        val body = seal("$id.text", text, header)
        write(file, ByteBuffer.allocate(4 + header.size).putInt(header.size).put(header).array(), body)
    }

    fun load(id: String): Draft = readDraft(checkedId(id)) { metadata, header, input ->
        val text = open("$id.text", input.readBytes(), header).decodeToString(throwOnInvalidSequence = true)
        val start = metadata.getInt("start")
        val end = metadata.getInt("end")
        check(start in 0..text.length && end in 0..text.length)
        Draft(id, text, start, end, metadata.getLong("updated"))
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

    private fun <T> readDraft(id: String, read: (JSONObject, ByteArray, DataInputStream) -> T): T =
        AtomicFile(File(root, "$id.draft")).openRead().use { stream ->
            val input = DataInputStream(stream)
            val size = input.readInt()
            if (size !in OVERHEAD..4096) throw IOException("Invalid draft header")
            val header = ByteArray(size).also { input.readFully(it) }
            val metadata = JSONObject(open("$id.head", header).decodeToString())
            if (stream.channel.size() != 4L + size + metadata.getLong("bytes") + OVERHEAD) {
                throw IOException("Invalid draft length")
            }
            read(metadata, header, input)
        }

    fun preferences(): Preferences {
        val data = JSONObject(readSetting("preferences") ?: return Preferences())
        return Preferences(
            endpoint = data.getString("endpoint"), model = data.getString("model"), apiKey = data.getString("apiKey"),
            size = data.getDouble("size").toFloat(), spacing = data.getDouble("spacing").toFloat(),
            dark = data.getBoolean("dark"), breathe = data.getBoolean("breathe"), motion = data.getBoolean("motion"),
            serif = data.getBoolean("serif"), offline = data.getBoolean("offline"),
        )
    }

    fun setPreferences(value: Preferences) {
        preferences() // Refuse to replace unreadable settings, even if the UI has defaults.
        val data = JSONObject()
            .put("endpoint", value.endpoint).put("model", value.model).put("apiKey", value.apiKey)
            .put("size", value.size.toDouble()).put("spacing", value.spacing.toDouble())
            .put("dark", value.dark).put("breathe", value.breathe).put("motion", value.motion)
            .put("serif", value.serif).put("offline", value.offline)
        writeSetting("preferences", data.toString())
    }

    fun lastId(): String? = readSetting("last")?.let { checkedId(it) }

    fun setLastId(id: String) {
        lastId()
        writeSetting("last", checkedId(id))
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

private const val IV_BYTES = 12
private const val OVERHEAD = IV_BYTES + 16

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
