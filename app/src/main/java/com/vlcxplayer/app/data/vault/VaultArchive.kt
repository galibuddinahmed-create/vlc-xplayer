package com.vlcxplayer.app.data.vault

import com.vlcxplayer.app.data.local.VaultVideoEntity
import java.io.*
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Independent, streamable backups. Never export the Android vault key or local paths. */
internal object VaultArchive {
    private const val MAGIC = 0x56424231 // VBB1
    internal const val BLOCK = 1024 * 1024
    private val rng = SecureRandom()

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
    private fun checksum(bytes: ByteArray) = hex(MessageDigest.getInstance("SHA-256").digest(bytes)).take(4)

    fun newCode(): String {
        val bytes = ByteArray(16).also(rng::nextBytes)
        return (hex(bytes) + checksum(bytes)).uppercase().chunked(4).joinToString("-")
    }

    fun parseCode(text: String): ByteArray {
        val s = text.filterNot { it.isWhitespace() || it == '-' }.lowercase()
        require(s.length == 36 && s.all { it in "0123456789abcdef" })
        val key = ByteArray(16) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        require(s.endsWith(checksum(key)))
        return key
    }

    // Each archive has an independent 256-bit subkey and monotonic GCM nonces.
    private class Frames(secret: ByteArray, salt: ByteArray) {
        private val key = SecretKeySpec(Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(secret, "HmacSHA256"))
            doFinal(salt)
        }, "AES")
        private var index = 0L
        private fun cipher(mode: Int) = Cipher.getInstance("AES/GCM/NoPadding").apply {
            val nonce = ByteBuffer.allocate(12).putInt(MAGIC).putLong(index++).array()
            init(mode, key, GCMParameterSpec(128, nonce))
        }

        fun write(out: DataOutputStream, plain: ByteArray, size: Int = plain.size) {
            require(size in 1..BLOCK)
            val bytes = cipher(Cipher.ENCRYPT_MODE).doFinal(plain, 0, size)
            out.writeInt(bytes.size)
            out.write(bytes)
        }

        fun read(input: DataInputStream): ByteArray {
            val n = input.readInt()
            require(n in 17..BLOCK + 16)
            val data = ByteArray(n)
            input.readFully(data)
            return cipher(Cipher.DECRYPT_MODE).doFinal(data)
        }
    }

    fun write(
        item: VaultVideoEntity, local: ByteArray, secret: ByteArray, stream: OutputStream,
        checkActive: () -> Unit = {}
    ) {
        val declared = requireNotNull(VaultMediaType.forArchive(null, item.mimeType)) { "Unsupported backup media type" }
        val mime = checkNotNull(VaultMediaType.forArchive(item.displayName, declared))
        require(UUID.fromString(item.id).toString() == item.id && item.displayName.isNotBlank())
        val file = File(item.encryptedFilePath)
        require(item.sizeBytes > 0 && file.length() - VaultCrypto.HEADER_SIZE == item.sizeBytes)
        val thumb = item.encryptedThumbPath?.let { File(it) }?.takeIf { it.length() in 25L..524288L }
            ?.let { runCatching { VaultCrypto.decryptBytes(it, local) }.getOrNull() } ?: byteArrayOf()
        val meta = ByteArrayOutputStream()
        DataOutputStream(meta).use {
            it.writeUTF(item.id)
            it.writeUTF(item.displayName)
            it.writeUTF(mime)
            it.writeUTF(item.originalFolderName)
            it.writeLong(item.sizeBytes)
            it.writeLong(item.durationMs)
            it.writeInt(item.width)
            it.writeInt(item.height)
            it.writeLong(item.addedAt)
            it.write(thumb)
        }
        val out = DataOutputStream(stream)
        val salt = ByteArray(32).also(rng::nextBytes)
        out.writeInt(MAGIC)
        out.write(salt)
        val frames = Frames(secret, salt)
        frames.write(out, meta.toByteArray())
        val buffer = ByteArray(BLOCK)
        var used = 0
        val sink = object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
            override fun write(b: ByteArray, off: Int, len: Int) {
                checkActive()
                var pos = off
                while (pos < off + len) {
                    val n = minOf(BLOCK - used, off + len - pos)
                    b.copyInto(buffer, used, pos, pos + n)
                    pos += n
                    used += n
                    if (used == BLOCK) {
                        frames.write(out, buffer)
                        used = 0
                    }
                }
            }
        }
        VaultCrypto.streamDecryptedRange(file, local, 0, item.sizeBytes, sink)
        if (used > 0) frames.write(out, buffer, used)
        out.flush()
    }

    /** Consumes through authenticated EOF before the caller may publish a restored item. */
    fun read(stream: InputStream, secret: ByteArray, consume: (VaultVideoEntity, ByteArray, InputStream) -> Unit): VaultVideoEntity {
        val input = DataInputStream(stream)
        require(input.readInt() == MAGIC)
        val salt = ByteArray(32).also { input.readFully(it) }
        val frames = Frames(secret, salt)
        val meta = DataInputStream(frames.read(input).inputStream())
        val id = meta.readUTF()
        require(UUID.fromString(id).toString() == id)
        val name = meta.readUTF()
        val mime = requireNotNull(VaultMediaType.forArchive(name, meta.readUTF())) {
            "Unsupported backup media type"
        }
        val folder = meta.readUTF()
        val size = meta.readLong()
        require(size > 0 && name.isNotBlank())
        val item = VaultVideoEntity(id, name, meta.readLong(), size, meta.readInt(), meta.readInt(),
            mime, "", null, folder, meta.readLong())
        val media = object : InputStream() {
            var remaining = size
            var current = byteArrayOf()
            var pos = 0
            override fun read(): Int {
                val b = ByteArray(1)
                return if (read(b) < 0) -1 else b[0].toInt() and 255
            }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                if (remaining == 0L) return -1
                if (pos == current.size) {
                    current = frames.read(input)
                    require(current.size.toLong() == minOf(BLOCK.toLong(), remaining))
                    pos = 0
                }
                val n = minOf(len, current.size - pos)
                current.copyInto(b, off, pos, pos + n)
                pos += n
                remaining -= n
                return n
            }
        }
        consume(item, meta.readBytes(), media)
        check(media.remaining == 0L && input.read() == -1)
        return item
    }

    fun mediaDigest(item: VaultVideoEntity, local: ByteArray, checkActive: () -> Unit = {}): ByteArray {
        val file = File(item.encryptedFilePath)
        require(item.sizeBytes > 0 && file.length() - VaultCrypto.HEADER_SIZE == item.sizeBytes)
        val hash = MessageDigest.getInstance("SHA-256")
        val sink = object : OutputStream() {
            override fun write(b: Int) {
                checkActive()
                hash.update(b.toByte())
            }
            override fun write(b: ByteArray, off: Int, len: Int) {
                checkActive()
                hash.update(b, off, len)
            }
        }
        VaultCrypto.streamDecryptedRange(file, local, 0, item.sizeBytes, sink)
        return hash.digest()
    }

    /** Authenticate metadata, frame order, end of stream and every byte; don't stage a file. */
    fun authenticatedMediaDigest(
        input: InputStream, secret: ByteArray,
        metadataVerified: () -> Unit = {},
        checkActive: () -> Unit = {}
    ): Pair<VaultVideoEntity, ByteArray> {
        val digest = MessageDigest.getInstance("SHA-256")
        val item = read(input, secret) { _, _, media ->
            metadataVerified()
            val bytes = ByteArray(65536)
            while (true) {
                checkActive()
                val count = media.read(bytes)
                if (count < 0) break
                digest.update(bytes, 0, count)
            }
        }
        return item to digest.digest()
    }

    fun verify(input: InputStream, secret: ByteArray): VaultVideoEntity = read(input, secret) { _, _, media ->
        val buffer = ByteArray(65536)
        while (media.read(buffer) >= 0) Unit
    }
}
