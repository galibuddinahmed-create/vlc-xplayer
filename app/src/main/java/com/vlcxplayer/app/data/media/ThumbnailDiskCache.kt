package com.vlcxplayer.app.data.media

import java.io.File
import java.io.OutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

internal fun thumbnailRevision(modified: Long, generation: Long, bytes: Long): String? =
    if (modified > 0 || generation > 0) "$modified:$generation:$bytes" else null

/** App-owned cache only. Unknown source revisions are never cached across fetches. */
internal class ThumbnailDiskCache(private val directory: File, private val maxBytes: Long = 32L * 1024 * 1024) {
    fun read(uri: String, revision: String): File? = synchronized(lock) {
        val file = File(directory, key(uri, revision))
        if (!file.isFile || file.length() == 0L) return@synchronized null
        val now = System.currentTimeMillis()
        if (now - file.lastModified() >= LAST_MODIFIED_THROTTLE_MS) {
            file.setLastModified(now)
        }
        file
    }

    fun write(uri: String, revision: String, encode: (OutputStream) -> Boolean) {
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) return
        val temporary = File.createTempFile("pending-", ".tmp", directory)
        try {
            val success = temporary.outputStream().use(encode)
            if (!success || temporary.length() !in 1..maxBytes) return
            synchronized(lock) {
                // Same directory: readers open either the old complete JPEG or the new one.
                val target = File(directory, key(uri, revision)).toPath()
                try {
                    Files.move(temporary.toPath(), target,
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(temporary.toPath(), target, StandardCopyOption.REPLACE_EXISTING)
                }
                pruneLocked()
            }
        } finally {
            temporary.delete()
        }
    }

    private fun pruneLocked() {
        val files = directory.listFiles()?.filter { it.isFile && it.extension == "jpg" }.orEmpty()
        var used = files.sumOf(File::length)
        for (file in files.sortedWith(compareBy<File> { it.lastModified() }.thenBy { it.name })) {
            if (used <= maxBytes) break
            val length = file.length()
            if (file.delete()) used -= length
        }
        // Process termination can interrupt encoding. Never remove a recent writer's staging file.
        val staleBefore = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        directory.listFiles()?.forEach { file ->
            if (file.name.startsWith("pending-") && file.extension == "tmp" && file.lastModified() < staleBefore) file.delete()
        }
    }

    private fun key(uri: String, revision: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest("$uri\u0000$revision".toByteArray(Charsets.UTF_8))
        val hex = "0123456789abcdef"
        return buildString {
            append("v2-")
            for (byte in digest) {
                val value = byte.toInt() and 0xff
                append(hex[value ushr 4])
                append(hex[value and 15])
            }
            append(".jpg")
        }
    }

    private companion object {
        const val LAST_MODIFIED_THROTTLE_MS = 60 * 60 * 1000L
        val lock = Any()
    }
}
