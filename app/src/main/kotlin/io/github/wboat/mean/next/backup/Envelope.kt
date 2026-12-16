package io.github.wboat.mean.next.backup

import java.io.*
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

// Version 1 binds the header, sequence and byte count to each frame. A final
// authenticated empty frame distinguishes clean EOF from a truncated stream.
private const val MAGIC = 0x4D454101
private const val CHUNK = 64 * 1024
internal const val ARCHIVE_LIMIT = 256L * 1024 * 1024

private fun key(password: CharArray, salt: ByteArray): SecretKeySpec {
    require(password.size in 8..256 && password.any { !it.isWhitespace() })
    val spec = PBEKeySpec(password, salt, 600_000, 256)
    return try {
        val bytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        try { SecretKeySpec(bytes, "AES") } finally { bytes.fill(0) }
    } finally { spec.clearPassword() }
}

private class Frames(private val secret: SecretKeySpec, private val salt: ByteArray) {
    private var index = 0L
    fun crypt(data: ByteArray, count: Int, encrypt: Boolean): ByteArray {
        // The buffered writer needs at most two records per full chunk plus EOF.
        require(index <= 2 * ARCHIVE_LIMIT / CHUNK + 2)
        val nonce = ByteBuffer.allocate(12).putInt(MAGIC).putLong(index++).array()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE, secret, GCMParameterSpec(128, nonce))
        cipher.updateAAD(salt)
        cipher.updateAAD(ByteBuffer.allocate(4).putInt(count).array())
        return cipher.doFinal(data, 0, if (encrypt) count else count + 16)
    }
}

internal fun seal(out: OutputStream, password: CharArray, body: DataOutputStream.() -> Unit) {
    val salt = ByteArray(32).also { SecureRandom().nextBytes(it) }
    val frames = Frames(key(password, salt), salt)
    val sink = DataOutputStream(out)
    sink.writeInt(MAGIC)
    sink.write(salt)
    val framed = object : OutputStream() {
        var total = 36L
        override fun write(b: Int) = write(byteArrayOf(b.toByte()))
        override fun write(b: ByteArray, off: Int, len: Int) {
            var i = off
            while (i < off + len) {
                val n = minOf(CHUNK, off + len - i)
                frame(if (i == 0) b else b.copyOfRange(i, i + n), n)
                i += n
            }
        }
        fun frame(b: ByteArray, count: Int) {
            total += count + 20L
            require(total <= ARCHIVE_LIMIT)
            sink.writeInt(count)
            sink.write(frames.crypt(b, count, true))
        }
    }
    DataOutputStream(BufferedOutputStream(framed, CHUNK)).apply { body(); flush() }
    framed.frame(byteArrayOf(), 0)
    sink.flush()
}

internal fun unseal(stream: InputStream, password: CharArray): DataInputStream {
    val src = DataInputStream(stream)
    require(src.readInt() == MAGIC)
    val salt = ByteArray(32).also { src.readFully(it) }
    val frames = Frames(key(password, salt), salt)
    return DataInputStream(object : InputStream() {
        var total = 36L
        var bytes = byteArrayOf()
        var cursor = 0
        var done = false
        fun ready(): Boolean {
            if (done) return false
            if (cursor == bytes.size) {
                val count = src.readInt()
                total += count + 20L
                require(count in 0..CHUNK && total <= ARCHIVE_LIMIT)
                bytes = frames.crypt(ByteArray(count + 16).also { src.readFully(it) }, count, false)
                cursor = 0
                if (count == 0) {
                    require(src.read() == -1)
                    done = true
                    return false
                }
            }
            return true
        }
        override fun read() = if (ready()) bytes[cursor++].toInt() and 255 else -1
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (!ready()) return -1
            val n = minOf(len, bytes.size - cursor)
            bytes.copyInto(b, off, cursor, cursor + n)
            cursor += n
            return n
        }
    })
}
