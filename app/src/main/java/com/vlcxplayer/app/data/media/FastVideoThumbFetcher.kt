package com.vlcxplayer.app.data.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Size
import coil.ImageLoader
import coil.decode.DataSource
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.request.Options
import androidx.core.graphics.drawable.toDrawable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * Ultra-fast, scroll-safe video thumbnail fetcher:
 * 1. Checks a lightweight local JPEG disk cache first (instant ~1ms load, zero video demuxing).
 * 2. On Android 10+, uses OS-cached ContentResolver.loadThumbnail (microseconds, hardware-cached).
 * 3. Falls back to MediaMetadataRetriever keyframe at 0us (never seeks deep into 4K files).
 * 4. Caps concurrency to 2 background threads so fast flinging never saturates CPU or storage I/O.
 */
class FastVideoThumbFetcher(
    private val context: Context,
    private val uri: Uri,
    private val options: Options
) : Fetcher {

    companion object {
        @OptIn(ExperimentalCoroutinesApi::class)
        private val thumbDispatcher = Dispatchers.IO.limitedParallelism(2)
        private const val THUMB_W = 320
        private const val THUMB_H = 192
    }

    override suspend fun fetch(): FetchResult? = withContext(thumbDispatcher) {
        val cacheDir = File(context.cacheDir, "video_thumbs").apply { if (!exists()) mkdirs() }
        val key = "${uri.toString().hashCode().toUInt()}.jpg"
        val cacheFile = File(cacheDir, key)

        // 1. Fast disk cache hit (~1ms)
        if (cacheFile.exists() && cacheFile.length() > 512L) {
            val decodeOpts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val cachedBitmap = runCatching { BitmapFactory.decodeFile(cacheFile.absolutePath, decodeOpts) }.getOrNull()
            if (cachedBitmap != null) {
                return@withContext DrawableResult(
                    drawable = cachedBitmap.toDrawable(context.resources),
                    isSampled = true,
                    dataSource = DataSource.DISK
                )
            }
        }

        // 2. OS hardware-cached thumbnail (Android 10+)
        var bitmap: Bitmap? = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && uri.scheme.equals("content", ignoreCase = true)) {
            bitmap = runCatching {
                context.contentResolver.loadThumbnail(uri, Size(THUMB_W, THUMB_H), null)
            }.getOrNull()
        }

        // 3. Lightweight fallback: nearest sync frame at t=0 (fast, no deep seeking)
        if (bitmap == null) {
            bitmap = extractKeyframeFallback(context, uri)
        }

        if (bitmap == null) return@withContext null

        // Downscale if needed & save compressed JPEG to disk cache for instant future scrolling
        val scaled = scaleDownIfNeeded(bitmap, THUMB_W, THUMB_H)
        if (scaled !== bitmap) {
            bitmap.recycle()
        }

        runCatching {
            FileOutputStream(cacheFile).use { fos ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 78, fos)
            }
        }

        DrawableResult(
            drawable = scaled.toDrawable(context.resources),
            isSampled = true,
            dataSource = DataSource.DISK
        )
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
            runCatching { retriever.release() }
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
            return FastVideoThumbFetcher(context.applicationContext, data, options)
        }
    }
}
