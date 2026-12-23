package com.vlcxplayer.app.data.media

import android.net.Uri
import androidx.compose.runtime.Immutable
import java.util.Locale

@Immutable
data class VideoItem(
    val id: Long,
    val uri: Uri,
    val title: String,
    val displayName: String,
    val bucketId: String,
    val folderName: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val width: Int,
    val height: Int,
    val dateAddedSec: Long,
    val mimeType: String,
    val relativePath: String,
    val thumbnailRevision: String? = null
) {
    val resolutionBadge: String?
        get() = resolutionBadgeFor(width, height)
}

// The short edge represents display height in either orientation. This avoids
// promoting a 1080p ultrawide or a rotated clip solely because its long edge changed.
internal fun resolutionBadgeFor(width: Int, height: Int): String? = when (minOf(width, height)) {
    in 2100..Int.MAX_VALUE -> "4K"
    in 1400..2099 -> "2K"
    in 1000..1399 -> "1080P"
    in 700..999 -> "720P"
    in 460..699 -> "480P"
    else -> null
}

@Immutable
data class VideoRowUiModel(
    val video: VideoItem,
    val durationText: String,
    val sizeText: String,
    val dimensionsText: String,
    val resolutionBadge: String?,
    val progress: Float,
    val hasSubtitle: Boolean,
    val hasResume: Boolean
)

@Immutable
data class VideoFolder(
    val bucketId: String,
    val name: String,
    val videos: List<VideoRowUiModel>,
    val videoCount: Int,
    val totalSizeText: String,
    val unwatchedCount: Int,
    val coverUri: Uri?
) {
    val coverRevision: String? get() = videos.firstOrNull()?.video?.thumbnailRevision
}

object Formatters {
    fun formatDuration(ms: Long): String {
        if (ms <= 0L) return "00:00"
        val totalSeconds = ms / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0) {
            String.format(Locale.ROOT, "%02d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.ROOT, "%02d:%02d", minutes, seconds)
        }
    }

    fun formatFileSize(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val kb = 1024.0
        val mb = kb * 1024.0
        val gb = mb * 1024.0
        return when {
            bytes >= gb -> String.format(Locale.ROOT, "%.2f GB", bytes / gb)
            bytes >= mb -> String.format(Locale.ROOT, "%.1f MB", bytes / mb)
            bytes >= kb -> String.format(Locale.ROOT, "%.0f KB", bytes / kb)
            else -> "$bytes B"
        }
    }
}
