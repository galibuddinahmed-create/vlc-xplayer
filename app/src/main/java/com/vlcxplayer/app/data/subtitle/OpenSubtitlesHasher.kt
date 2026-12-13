package com.vlcxplayer.app.data.subtitle

import com.vlcxplayer.app.util.recoverableResult
import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class VideoHashInfo(
    val openSubtitlesHash: String,
    val fileSize: Long
)

/**
 * Computes the standard 64-bit OpenSubtitles movie hash:
 * hash = fileSize + sum(little-endian uint64 of first 64KB) + sum(little-endian uint64 of last 64KB).
 * Allows exact release/frame-accurate subtitle lookup without uploading any file data.
 */
object OpenSubtitlesHasher {
    private const val HASH_CHUNK_SIZE = 65536 // 64 KB

    suspend fun compute(context: Context, uri: Uri): VideoHashInfo? = withContext(Dispatchers.IO) {
        if (uri.scheme.equals("http", true) || uri.scheme.equals("https", true) || uri.scheme.equals("rtsp", true)) {
            return@withContext null
        }
        recoverableResult {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                val size = afd.length
                if (size < 2L * HASH_CHUNK_SIZE) return@use null

                FileInputStream(afd.fileDescriptor).channel.use { channel ->
                    val head = ByteBuffer.allocate(HASH_CHUNK_SIZE).order(ByteOrder.LITTLE_ENDIAN)
                    val tail = ByteBuffer.allocate(HASH_CHUNK_SIZE).order(ByteOrder.LITTLE_ENDIAN)

                    channel.position(afd.startOffset)
                    readFully(channel, head)
                    head.flip()

                    channel.position(afd.startOffset + size - HASH_CHUNK_SIZE)
                    readFully(channel, tail)
                    tail.flip()

                    var hash = size
                    while (head.remaining() >= 8) {
                        hash += head.long
                    }
                    while (tail.remaining() >= 8) {
                        hash += tail.long
                    }

                    VideoHashInfo(
                        openSubtitlesHash = String.format("%016x", hash),
                        fileSize = size
                    )
                }
            }
        }.getOrNull()
    }

    private fun readFully(channel: java.nio.channels.FileChannel, buffer: ByteBuffer) {
        while (buffer.hasRemaining()) {
            val read = channel.read(buffer)
            check(read > 0) { "Incomplete hash chunk" }
        }
    }
}
