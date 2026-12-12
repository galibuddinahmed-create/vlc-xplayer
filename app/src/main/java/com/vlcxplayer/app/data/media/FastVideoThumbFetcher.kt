package com.vlcxplayer.app.data.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Size
import androidx.core.graphics.drawable.toDrawable
import coil.ImageLoader
import coil.decode.DataSource
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.request.Options
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.coroutineContext

/**
 * Crash-safe, scroll-safe video thumbnail fetcher:
 * 1. Local JPEG disk cache hit (~1ms).
 * 2. Android 10+ OS-cached ContentResolver.loadThumbnail.
 * 3. Safe MediaMetadataRetriever keyframe-at-0 fallback.
 * 4. Caps decode concurrency to 2 background threads and guards against OOM/corrupt files.
 */
class FastVideoThumbFetcher(
    private val context: Context,
    private val uri: Uri
) : Fetcher {

    companion object {
        @OptIn(ExperimentalCoroutinesApi::class)
        private val thumbDispatcher = Dispatchers.IO.limitedParallelism(2)
        private const val THUMB_W = 320
        private const val THUMB_H = 192
    }

    override suspend fun fetch(): FetchResult? = withContext(thumbDispatcher) {
        try {
            val address = uri.toString()
            val revision = lookupRevision()
            val cache = ThumbnailDiskCache(File(context.cacheDir, "video_thumbs"))
            val cacheFile = revision?.let { bestEffort { cache.read(address, it) } }
            if (cacheFile != null) {
                val decodeOpts = BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                val cachedBitmap = bestEffort { BitmapFactory.decodeFile(cacheFile.absolutePath, decodeOpts) }
                if (cachedBitmap != null && !cachedBitmap.isRecycled) {
                    return@withContext DrawableResult(
                        drawable = cachedBitmap.toDrawable(context.resources),
                        isSampled = true,
                        dataSource = DataSource.DISK
                    )
                }
            }

            coroutineContext.ensureActive()
            var bitmap: Bitmap? = null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && uri.scheme.equals("content", ignoreCase = true)) {
                bitmap = bestEffort {
                    context.contentResolver.loadThumbnail(uri, Size(THUMB_W, THUMB_H), null)
                }
            }

            if (bitmap == null) {
                bitmap = extractKeyframeFallback(context, uri)
            }

            if (bitmap == null || bitmap.isRecycled) return@withContext null

            val scaled = bestEffort { scaleDownIfNeeded(bitmap, THUMB_W, THUMB_H) } ?: bitmap
            if (scaled !== bitmap && !bitmap.isRecycled) {
                bitmap.recycle()
            }

            coroutineContext.ensureActive()
            if (revision != null) {
                bestEffort {
                    cache.write(address, revision) { out -> scaled.compress(Bitmap.CompressFormat.JPEG, 78, out) }
                }
            }

            DrawableResult(
                drawable = scaled.toDrawable(context.resources),
                isSampled = true,
                dataSource = DataSource.DISK
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    private fun lookupRevision(): String? = bestEffort {
        if (uri.scheme.equals("file", ignoreCase = true)) {
            val file = uri.path?.let(::File) ?: return@bestEffort null
            return@bestEffort thumbnailRevision(file.lastModified(), 0, file.length())
        }
        val mediaStore = uri.authority == MediaStore.AUTHORITY
        val modified = if (mediaStore) MediaStore.MediaColumns.DATE_MODIFIED else DocumentsContract.Document.COLUMN_LAST_MODIFIED
        val columns = if (mediaStore && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            arrayOf(modified, OpenableColumns.SIZE, MediaStore.MediaColumns.GENERATION_MODIFIED)
        } else arrayOf(modified, OpenableColumns.SIZE)
        context.contentResolver.query(uri, columns, null, null, null)?.use { c ->
            if (!c.moveToFirst()) return@use null
            fun value(column: String): Long = c.getColumnIndex(column).takeIf { it >= 0 }?.let(c::getLong) ?: 0L
            val generation = if (mediaStore && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                value(MediaStore.MediaColumns.GENERATION_MODIFIED)
            } else 0L
            thumbnailRevision(value(modified), generation, value(OpenableColumns.SIZE))
        }
    }

    private inline fun <T> bestEffort(action: () -> T): T? = try {
        action()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }

    private fun extractKeyframeFallback(context: Context, uri: Uri): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            bestEffort {
                retriever.setDataSource(context, uri)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    retriever.getScaledFrameAtTime(
                        0L,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                        THUMB_W,
                        THUMB_H
                    )
                } else {
                    retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                }
            }
        } finally {
            bestEffort { retriever.release() }
        }
    }

    private fun scaleDownIfNeeded(src: Bitmap, maxW: Int, maxH: Int): Bitmap {
        if (src.width <= maxW && src.height <= maxH) return src
        val ratio = minOf(maxW.toFloat() / src.width, maxH.toFloat() / src.height)
        val w = (src.width * ratio).toInt().coerceAtLeast(1)
        val h = (src.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, w, h, true)
    }

    class Factory(private val context: Context) : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
            val scheme = data.scheme?.lowercase() ?: return null
            if (scheme != "content" && scheme != "file") return null
            return FastVideoThumbFetcher(context.applicationContext, data)
        }
    }
}
