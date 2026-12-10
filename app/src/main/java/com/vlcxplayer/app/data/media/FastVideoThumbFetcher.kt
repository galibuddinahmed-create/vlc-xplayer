package com.vlcxplayer.app.data.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Size
import androidx.core.graphics.drawable.toDrawable
import coil.ImageLoader
import coil.decode.DataSource
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.request.Options
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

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
            val cacheDir = File(context.cacheDir, "video_thumbs").apply { if (!exists()) mkdirs() }
            val key = "${uri.toString().hashCode().toUInt()}.jpg"
            val cacheFile = File(cacheDir, key)

            if (cacheFile.exists() && cacheFile.length() > 512L) {
                val decodeOpts = BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                val cachedBitmap = try {
                    BitmapFactory.decodeFile(cacheFile.absolutePath, decodeOpts)
                } catch (_: Throwable) {
                    null
                }
                if (cachedBitmap != null && !cachedBitmap.isRecycled) {
                    return@withContext DrawableResult(
                        drawable = cachedBitmap.toDrawable(context.resources),
                        isSampled = true,
                        dataSource = DataSource.DISK
                    )
                }
            }

            var bitmap: Bitmap? = null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && uri.scheme.equals("content", ignoreCase = true)) {
                bitmap = try {
                    context.contentResolver.loadThumbnail(uri, Size(THUMB_W, THUMB_H), null)
                } catch (_: Throwable) {
                    null
                }
            }

            if (bitmap == null) {
                bitmap = extractKeyframeFallback(context, uri)
            }

            if (bitmap == null || bitmap.isRecycled) return@withContext null

            val scaled = try {
                scaleDownIfNeeded(bitmap, THUMB_W, THUMB_H)
            } catch (_: Throwable) {
                bitmap
            }
            if (scaled !== bitmap && !bitmap.isRecycled) {
                bitmap.recycle()
            }

            try {
                FileOutputStream(cacheFile).use { fos ->
                    scaled.compress(Bitmap.CompressFormat.JPEG, 78, fos)
                }
            } catch (_: Throwable) {
                // Ignore disk cache write errors
            }

            DrawableResult(
                drawable = scaled.toDrawable(context.resources),
                isSampled = true,
                dataSource = DataSource.DISK
            )
        } catch (_: Throwable) {
            null
        }
    }

    private fun extractKeyframeFallback(context: Context, uri: Uri): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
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
        } catch (_: Throwable) {
            null
        } finally {
            try {
                retriever.release()
            } catch (_: Throwable) {
            }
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
