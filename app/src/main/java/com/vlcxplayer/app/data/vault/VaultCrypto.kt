package com.vlcxplayer.app.data.vault

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.math.BigInteger
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Cryptographic engine for Velo Vault (Gallery Vault style):
 * - PIN verification: PBKDF2WithHmacSHA256 (60,000 iterations + 16-byte random salt).
 * - Master key protection: 256-bit AES master key wrapped with Android Keystore AES/GCM key.
 * - File encryption: AES-256-CTR with 24-byte header ("VLT1" magic + 4-byte reserved + 16-byte random IV).
 *   CTR mode allows O(1) random-access byte-range decryption so LibVLC streams & seeks encrypted
 *   4K videos directly from RAM with ZERO unencrypted temporary files written to storage.
 */
object VaultCrypto {

    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEYSTORE_ALIAS = "velo_vault_keystore_master_v1"
    private const val PBKDF2_ITERATIONS = 60_000
    private const val PBKDF2_KEY_BITS = 256

    val MAGIC_HEADER = byteArrayOf('V'.code.toByte(), 'L'.code.toByte(), 'T'.code.toByte(), '1'.code.toByte())
    const val HEADER_SIZE = 24 // 4 magic + 4 reserved + 16 IV
    private const val AES_BLOCK_SIZE = 16
    private val secureRandom = SecureRandom()

    fun generateSaltBase64(): String {
        val salt = ByteArray(16)
        secureRandom.nextBytes(salt)
        return Base64.encodeToString(salt, Base64.NO_WRAP)
    }

    fun hashPinBase64(pin: String, saltBase64: String): String {
        val salt = Base64.decode(saltBase64, Base64.NO_WRAP)
        val spec = PBEKeySpec(pin.toCharArray(), salt, PBKDF2_ITERATIONS, PBKDF2_KEY_BITS)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val derived = factory.generateSecret(spec).encoded
        spec.clearPassword()
        return Base64.encodeToString(derived, Base64.NO_WRAP)
    }

    fun verifyPin(pin: String, saltBase64: String, expectedHashBase64: String): Boolean {
        if (saltBase64.isBlank() || expectedHashBase64.isBlank()) return false
        val actual = Base64.decode(hashPinBase64(pin, saltBase64), Base64.NO_WRAP)
        val expected = Base64.decode(expectedHashBase64, Base64.NO_WRAP)
        return MessageDigest.isEqual(actual, expected)
    }

    fun generateRandomAes256Key(): ByteArray {
        val key = ByteArray(32)
        secureRandom.nextBytes(key)
        return key
    }

    /**
     * Wraps the raw 32-byte Vault AES key using a hardware-backed Android Keystore AES/GCM key.
     * Format: base64(12-byte GCM IV || ciphertext+tag).
     */
    fun wrapMasterKeyWithKeystore(rawMasterKey: ByteArray, alias: String = KEYSTORE_ALIAS): String {
        val ksKey = getOrCreateKeystoreKey(alias)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, ksKey)
        val iv = cipher.iv
        val encrypted = cipher.doFinal(rawMasterKey)
        val combined = ByteArray(iv.size + encrypted.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    fun unwrapMasterKeyWithKeystore(wrappedBase64: String, alias: String = KEYSTORE_ALIAS): ByteArray {
        val combined = Base64.decode(wrappedBase64, Base64.NO_WRAP)
        val iv = combined.copyOfRange(0, 12)
        val ciphertext = combined.copyOfRange(12, combined.size)
        val ksKey = checkNotNull(existingWrappingKey(alias)) { "Vault wrapping key is unavailable" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, ksKey, GCMParameterSpec(128, iv))
        return cipher.doFinal(ciphertext)
    }

    internal fun hasWrappingKey(alias: String = KEYSTORE_ALIAS): Boolean = existingWrappingKey(alias) != null

    private fun existingWrappingKey(alias: String): SecretKey? =
        KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }.getKey(alias, null) as? SecretKey

    @Synchronized
    private fun getOrCreateKeystoreKey(alias: String): SecretKey {
        val existing = existingWrappingKey(alias)
        if (existing != null) return existing

        val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGen.init(spec)
        return keyGen.generateKey()
    }

    /**
     * Encrypts an InputStream into a .vlt file using AES-256-CTR with a unique 16-byte random IV.
     * Returns total plaintext byte length written.
     */
    fun encryptStreamToFile(
        input: InputStream,
        destFile: File,
        masterKey: ByteArray,
        expectedBytes: Long = 0L,
        onBytesProcessed: (Long) -> Unit = {}
    ): Long {
        destFile.parentFile?.mkdirs()
        val iv = ByteArray(16)
        secureRandom.nextBytes(iv)

        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(masterKey, "AES"), IvParameterSpec(iv))

        var totalBytes = 0L
        val buffer = ByteArray(64 * 1024)
        destFile.outputStream().buffered().use { out ->
            out.write(MAGIC_HEADER)
            out.write(ByteArray(4)) // reserved
            out.write(iv)

            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                val enc = cipher.update(buffer, 0, read)
                if (enc != null && enc.isNotEmpty()) {
                    out.write(enc)
                }
                totalBytes += read
                onBytesProcessed(totalBytes)
            }
            val fin = cipher.doFinal()
            if (fin != null && fin.isNotEmpty()) {
                out.write(fin)
            }
        }
        require(totalBytes > 0 && (expectedBytes <= 0 || expectedBytes == totalBytes)) {
            "Incomplete vault import"
        }
        check(destFile.length() - HEADER_SIZE == totalBytes)
        return totalBytes
    }

    fun encryptBytes(plain: ByteArray, masterKey: ByteArray): ByteArray {
        val iv = ByteArray(16)
        secureRandom.nextBytes(iv)
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(masterKey, "AES"), IvParameterSpec(iv))
        val enc = cipher.doFinal(plain)
        return ByteArray(HEADER_SIZE + enc.size).also { out ->
            System.arraycopy(MAGIC_HEADER, 0, out, 0, 4)
            System.arraycopy(iv, 0, out, 8, 16)
            System.arraycopy(enc, 0, out, HEADER_SIZE, enc.size)
        }
    }

    fun <T> withDecryptedStream(file: File, key: ByteArray, block: (InputStream) -> T): T =
        java.io.DataInputStream(file.inputStream().buffered()).use { input ->
            val header = ByteArray(HEADER_SIZE)
            input.readFully(header)
            require(header.copyOfRange(0, 4).contentEquals(MAGIC_HEADER))
            val cipher = Cipher.getInstance("AES/CTR/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(header, 8, 16))
            javax.crypto.CipherInputStream(input, cipher).buffered().use(block)
        }

    fun decryptBytes(encryptedFile: File, masterKey: ByteArray): ByteArray? {
        if (!encryptedFile.exists() || encryptedFile.length() <= HEADER_SIZE) return null
        val all = encryptedFile.readBytes()
        if (all.size <= HEADER_SIZE || !all.copyOfRange(0, 4).contentEquals(MAGIC_HEADER)) return null
        val iv = all.copyOfRange(8, 24)
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(masterKey, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(all, HEADER_SIZE, all.size - HEADER_SIZE)
    }

    /**
     * Decrypts an entire .vlt file sequentially into an OutputStream (used for Restoring to Gallery).
     */
    fun decryptFileToStream(
        encryptedFile: File,
        output: OutputStream,
        masterKey: ByteArray,
        onBytesProcessed: (Long) -> Unit = {}
    ): Long {
        val plainLength = (encryptedFile.length() - HEADER_SIZE).coerceAtLeast(0L)
        require(plainLength > 0L) { "Empty vault file" }
        streamDecryptedRange(
            encryptedFile = encryptedFile,
            masterKey = masterKey,
            startOffset = 0L,
            length = plainLength,
            output = output,
            onBytesProcessed = onBytesProcessed
        )
        return plainLength
    }

    /**
     * Random-access AES-256-CTR byte-range decryption:
     * Streams plaintext bytes [startOffset, startOffset + length) directly to [output] without
     * ever decrypting preceding bytes or writing any plaintext file to disk.
     */
    fun streamDecryptedRange(
        encryptedFile: File,
        masterKey: ByteArray,
        startOffset: Long,
        length: Long,
        output: OutputStream,
        onBytesProcessed: (Long) -> Unit = {}
    ) {
        require(startOffset >= 0 && length >= 0)
        RandomAccessFile(encryptedFile, "r").use { raf ->
            val header = ByteArray(HEADER_SIZE)
            require(startOffset <= raf.length() - HEADER_SIZE - length) { "Incomplete vault range" }
            raf.readFully(header)
            require(header.copyOfRange(0, 4).contentEquals(MAGIC_HEADER)) { "Invalid vault header" }
            val baseIv = header.copyOfRange(8, 24)

            val blockIndex = startOffset / AES_BLOCK_SIZE
            val intraBlockSkip = (startOffset % AES_BLOCK_SIZE).toInt()
            val shiftedIv = addCounterToIv(baseIv, blockIndex)

            val cipher = Cipher.getInstance("AES/CTR/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(masterKey, "AES"), IvParameterSpec(shiftedIv))

            // Seek to the aligned AES block containing startOffset
            val alignedFilePos = HEADER_SIZE + blockIndex * AES_BLOCK_SIZE
            raf.seek(alignedFilePos)

            val buffer = ByteArray(64 * 1024)
            var remaining = length + intraBlockSkip
            var skip = intraBlockSkip
            var streamed = 0L

            fun emit(bytes: ByteArray?) {
                if (bytes == null) return
                val discard = minOf(skip, bytes.size)
                skip -= discard
                val count = bytes.size - discard
                if (count > 0) {
                    output.write(bytes, discard, count)
                    streamed += count
                    onBytesProcessed(streamed)
                }
            }

            while (remaining > 0L) {
                val count = minOf(buffer.size.toLong(), remaining).toInt()
                raf.readFully(buffer, 0, count)
                remaining -= count
                emit(cipher.update(buffer, 0, count))
            }
            emit(cipher.doFinal())
            check(streamed == length)
            output.flush()
        }
    }

    /**
     * Increments a 128-bit big-endian CTR counter IV by [blockOffset].
     */
    internal fun addCounterToIv(baseIv: ByteArray, blockOffset: Long): ByteArray {
        if (blockOffset == 0L) return baseIv.copyOf()
        val ivNum = BigInteger(1, baseIv)
        val sum = ivNum.add(BigInteger.valueOf(blockOffset))
        val mod = BigInteger.ONE.shiftLeft(128)
        val wrapped = sum.mod(mod)
        val raw = wrapped.toByteArray()
        val result = ByteArray(16)
        val copyLen = minOf(16, raw.size)
        System.arraycopy(raw, raw.size - copyLen, result, 16 - copyLen, copyLen)
        return result
    }
}
