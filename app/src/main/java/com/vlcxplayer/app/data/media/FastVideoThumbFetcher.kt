package com.vlcxplayer.app.data.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.LruCache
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
import coil.size.Dimension
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.coroutineContext

internal const val VELO_THUMBNAIL_REVISION = "velo.thumbnailRevision"

/**
 * Crash-safe, scroll-safe video thumbnail fetcher:
 * 1. Local JPEG disk cache hit (~1ms).
 * 2. Android 10+ OS-cached ContentResolver.loadThumbnail.
 * 3. Safe MediaMetadataRetriever keyframe-at-0 fallback.
 * 4. Caps decode concurrency to 2 background threads and guards against OOM/corrupt files.
 */
class FastVideoThumbFetcher(
    private val context: Context,
    private val uri: Uri,
    private val requestedRevision: String?,
    private val thumbWidth: Int,
    private val thumbHeight: Int
) : Fetcher {

    companion object {
        @OptIn(ExperimentalCoroutinesApi::class)
        private val thumbDispatcher = Dispatchers.IO.limitedParallelism(2)
        private const val THUMB_W = 320
        private const val THUMB_H = 192
        private val lastFailure = LruCache<String, Long>(128)
    }

    override suspend fun fetch(): FetchResult? = withContext(thumbDispatcher) {
        try {
            val address = uri.toString()
            val revision = requestedRevision ?: lookupRevision()
            val variant = revision?.let { "${it}:${thumbWidth}x$thumbHeight" }
            val failureKey = variant?.let { "$address\n$it" } ?: "$address\nunknown"
            val failedAt = lastFailure.get(failureKey)
            if (failedAt != null && SystemClock.elapsedRealtime() - failedAt < 10_000L) return@withContext null
            val cache = ThumbnailDiskCache(File(context.cacheDir, "video_thumbs"))
            val cacheFile = variant?.let { bestEffort { cache.read(address, it) } }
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
                    context.contentResolver.loadThumbnail(uri, Size(thumbWidth, thumbHeight), null)
                }
            }

            if (bitmap == null) {
                bitmap = extractKeyframeFallback(context, uri)
            }

            if (bitmap == null || bitmap.isRecycled) {
                lastFailure.put(failureKey, SystemClock.elapsedRealtime())
                return@withContext null
            }
            lastFailure.remove(failureKey)

            val scaled = bestEffort { scaleDownIfNeeded(bitmap, thumbWidth, thumbHeight) } ?: bitmap
            if (scaled !== bitmap && !bitmap.isRecycled) {
                bitmap.recycle()
            }

            coroutineContext.ensureActive()
            if (variant != null) {
                bestEffort {
                    cache.write(address, variant) { out -> scaled.compress(Bitmap.CompressFormat.JPEG, 78, out) }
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
                        thumbWidth,
                        thumbHeight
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
            val width = (options.size.width as? Dimension.Pixels)?.px?.coerceIn(1, 640) ?: THUMB_W
            val height = (options.size.height as? Dimension.Pixels)?.px?.coerceIn(1, 360) ?: THUMB_H
            val revision = options.parameters.value<String>(VELO_THUMBNAIL_REVISION)
            return FastVideoThumbFetcher(context.applicationContext, data, revision, width, height)
        }
    }
}
