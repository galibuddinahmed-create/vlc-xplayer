package com.vlcxplayer.app.data.media

import android.net.Uri
import androidx.compose.runtime.Immutable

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
    val relativePath: String
) {
    val resolutionBadge: String?
        get() = when {
            height >= 2100 || width >= 3800 -> "4K"
            height >= 1400 || width >= 2500 -> "2K"
            height >= 1000 || width >= 1900 -> "1080P"
            height >= 700 || width >= 1200 -> "720P"
            height >= 460 -> "480P"
            else -> null
        }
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
)

object Formatters {
    fun formatDuration(ms: Long): String {
        if (ms <= 0L) return "00:00"
        val totalSeconds = ms / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0) {
            String.format("%02d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format("%02d:%02d", minutes, seconds)
        }
    }

    fun formatFileSize(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val kb = 1024.0
        val mb = kb * 1024.0
        val gb = mb * 1024.0
        return when {
            bytes >= gb -> String.format("%.2f GB", bytes / gb)
            bytes >= mb -> String.format("%.1f MB", bytes / mb)
            bytes >= kb -> String.format("%.0f KB", bytes / kb)
            else -> "$bytes B"
        }
    }
}
