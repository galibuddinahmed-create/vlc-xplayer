package com.vlcxplayer.app.data.local

import android.content.Context
import android.net.Uri
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.google.gson.JsonObject
import com.google.gson.JsonArray
import com.google.gson.JsonParser
import com.vlcxplayer.app.data.media.MediaStoreRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import java.io.InputStream

private const val MAX_ROWS = 500
private const val MAX_BYTES = 2 * 1024 * 1024
private const val MAX_OFFSET_MS = 3_600_000L

internal data class PortableSettings(
    val oledDarkMode: Boolean,
    val paletteId: String,
    val autoMatchLocalSubtitles: Boolean,
    val subtitleLanguage: String,
    val autoSyncOnDownload: Boolean,
    val hardwareAcceleration: Boolean,
    val isGridView: Boolean,
    val sortOrder: String,
    val subtitleAppearance: SubtitleAppearance
) {
    companion object {
        fun from(settings: AppSettings) = with(settings) {
            PortableSettings(oledDarkMode, paletteId, autoMatchLocalSubtitles, subtitleLanguage,
                autoSyncOnDownload, hardwareAcceleration, isGridView, sortOrder.name, subtitleAppearance)
        }
    }
}

internal data class PortableMediaKey(val filename: String, val size: Long)
internal data class PortablePlayback(
    val media: PortableMediaKey,
    val position: Long,
    val duration: Long,
    val subtitleDelay: Long,
    val audioDelay: Long,
    val speed: Float,
    val watchedAt: Long,
    val completed: Boolean,
    val played: Boolean
) {
    fun toEntity(uri: String, title: String) = PlaybackStateEntity(
        uriString = uri, title = title, positionMs = position, durationMs = duration,
        subtitleDelayMs = subtitleDelay, audioDelayMs = audioDelay, playbackSpeed = speed,
        lastPlayedAt = watchedAt, completed = completed, hasPlayed = played
    )
}

internal data class PortableBackup(val version: Int = 1, val settings: PortableSettings, val history: List<PortablePlayback>)

/** Explicit allowlist: no credentials, source URIs, stream URLs, document grants, or Vault records. */
internal object PortableBackupCodec {
    fun encode(backup: PortableBackup): ByteArray = JsonObject().apply {
        addProperty("version", backup.version)
        add("settings", JsonObject().apply {
            with(backup.settings) {
                addProperty("oledDarkMode", oledDarkMode)
                addProperty("paletteId", paletteId)
                addProperty("autoMatchLocalSubtitles", autoMatchLocalSubtitles)
                addProperty("subtitleLanguage", subtitleLanguage)
                addProperty("autoSyncOnDownload", autoSyncOnDownload)
                addProperty("hardwareAcceleration", hardwareAcceleration)
                addProperty("isGridView", isGridView)
                addProperty("sortOrder", sortOrder)
                add("subtitleAppearance", JsonObject().apply {
                    addProperty("textScalePct", subtitleAppearance.textScalePct)
                    addProperty("backgroundOpacityPct", subtitleAppearance.backgroundOpacityPct)
                    addProperty("bottomMarginPx", subtitleAppearance.bottomMarginPx)
                })
            }
        })
        add("history", JsonArray().apply {
            backup.history.forEach { row ->
                add(JsonObject().apply {
                    add("media", JsonObject().apply {
                        addProperty("filename", row.media.filename)
                        addProperty("size", row.media.size)
                    })
                    addProperty("position", row.position)
                    addProperty("duration", row.duration)
                    addProperty("subtitleDelay", row.subtitleDelay)
                    addProperty("audioDelay", row.audioDelay)
                    addProperty("speed", row.speed)
                    addProperty("watchedAt", row.watchedAt)
                    addProperty("completed", row.completed)
                    addProperty("played", row.played)
                })
            }
        })
    }.toString().toByteArray(Charsets.UTF_8)

    fun decode(input: InputStream): PortableBackup {
        val bytes = input.readUpToLimit()
        val text = bytes.toString(Charsets.UTF_8)
        requireShallowJson(text)
        val root = JsonReader(text.reader()).use { reader ->
            reader.strictness = Strictness.STRICT
            JsonParser.parseReader(reader).asJsonObject.also { require(reader.peek() == JsonToken.END_DOCUMENT) }
        }
        require(root.number("version") == 1L)
        val s = root.getAsJsonObject("settings")
        val settings = PortableSettings(s.flag("oledDarkMode"), s.string("paletteId", 32)
            .also { require(it.matches(Regex("[A-Z0-9_]+"))) },
            s.flag("autoMatchLocalSubtitles"),
            s.string("subtitleLanguage", 3).also { require(it.matches(Regex("[a-z]{3}"))) },
            s.flag("autoSyncOnDownload"), s.flag("hardwareAcceleration"),
            s.flag("isGridView"), SortOrder.valueOf(s.string("sortOrder", 32)).name,
            s.getAsJsonObject("subtitleAppearance")?.let { style ->
                SubtitleAppearance(
                    style.number("textScalePct").also { require(it in 75..160) }.toInt(),
                    style.number("backgroundOpacityPct").also { require(it in 0..100) }.toInt(),
                    style.number("bottomMarginPx").also { require(it in 0..160) }.toInt()
                )
            } ?: SubtitleAppearance())
        val history = root.getAsJsonArray("history")
        require(history.size() <= MAX_ROWS)
        val rows = history.map { value ->
            val row = value.asJsonObject
            val media = row.getAsJsonObject("media")
            val duration = row.number("duration")
            val position = row.number("position")
            val speed = row.getAsJsonPrimitive("speed").let { require(it.isNumber); it.asFloat }
            require(duration >= 0 && position >= 0 && (duration == 0L || position <= duration))
            require(speed in 0.25f..4f)
            PortablePlayback(
                PortableMediaKey(media.string("filename", 512), media.number("size").also { require(it > 0L) }),
                position, duration,
                row.number("subtitleDelay").also { require(it in -MAX_OFFSET_MS..MAX_OFFSET_MS) },
                row.number("audioDelay").also { require(it in -MAX_OFFSET_MS..MAX_OFFSET_MS) },
                speed, row.number("watchedAt").also { require(it >= 0) },
                row.flag("completed"), row.flag("played")
            )
        }
        require(rows.distinctBy { it.media }.size == rows.size)
        return PortableBackup(settings = settings, history = rows)
    }

    private fun requireShallowJson(text: String) {
        var layers = 0
        var inString = false
        var escaped = false
        text.forEach { char ->
            if (inString) {
                when {
                    escaped -> escaped = false
                    char == '\\' -> escaped = true
                    char == '"' -> inString = false
                }
            } else when (char) {
                '"' -> inString = true
                '{', '[' -> require(++layers <= 8)
                '}', ']' -> require(--layers >= 0)
            }
        }
        require(layers == 0 && !inString)
    }

    private fun InputStream.readUpToLimit(): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val chunk = ByteArray(16 * 1024)
        while (true) {
            val count = read(chunk)
            if (count < 0) return out.toByteArray()
            require(out.size() + count <= MAX_BYTES) { "Velo backup is too large" }
            out.write(chunk, 0, count)
        }
    }

    private fun JsonObject.string(key: String, limit: Int): String = getAsJsonPrimitive(key).let {
        require(it.isString)
        it.asString.also { value -> require(value.isNotBlank() && value.length <= limit && value.none { char -> char.isISOControl() }) }
    }
    private fun JsonObject.number(key: String): Long = getAsJsonPrimitive(key).let {
        require(it.isNumber)
        it.asString.toLong()
    }
    private fun JsonObject.flag(key: String): Boolean = getAsJsonPrimitive(key).let {
        require(it.isBoolean)
        it.asBoolean
    }
}

internal class PortableBackupRepository(
    context: Context,
    private val dao: PlaybackStateDao,
    private val preferences: UserPreferences
) {
    private val appContext = context.applicationContext
    private val media = MediaStoreRepository(appContext)

    private suspend fun availableMedia() = (try {
        media.loadAllVideos()
    } catch (_: SecurityException) {
        emptyList()
    })
        .filter { it.sizeBytes > 0 && it.displayName.isNotBlank() && it.displayName.length <= 512 &&
            it.displayName.none { char -> char.isISOControl() } }
        .groupBy { PortableMediaKey(it.displayName, it.sizeBytes) }
        .mapNotNull { (key, entries) -> entries.singleOrNull()?.let { key to it } }.toMap()

    suspend fun exportTo(uri: Uri): Int = withContext(Dispatchers.IO) {
        val saved = preferences.settings.first()
        val byUri = availableMedia().entries.associateBy { it.value.uri.toString() }
        val history = dao.recentForPortableBackup(MAX_ROWS).mapNotNull { state ->
            val media = byUri[state.uriString] ?: return@mapNotNull null
            val duration = state.durationMs.coerceAtLeast(0)
            val position = state.positionMs.coerceAtLeast(0).let { if (duration == 0L) it else it.coerceAtMost(duration) }
            PortablePlayback(media.key, position, duration, state.subtitleDelayMs.coerceIn(-MAX_OFFSET_MS, MAX_OFFSET_MS),
                state.audioDelayMs.coerceIn(-MAX_OFFSET_MS, MAX_OFFSET_MS),
                state.playbackSpeed.takeIf { it in 0.25f..4f } ?: 1f, state.lastPlayedAt.coerceAtLeast(0),
                state.completed, state.hasPlayed)
        }
        val bytes = PortableBackupCodec.encode(PortableBackup(settings = PortableSettings.from(saved), history = history))
        // Do not write a backup the same version of Velo cannot validate.
        PortableBackupCodec.decode(bytes.inputStream())
        checkNotNull(appContext.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
        history.size
    }

    suspend fun importFrom(uri: Uri): Pair<Int, Int> = withContext(Dispatchers.IO) {
        val backup = checkNotNull(appContext.contentResolver.openInputStream(uri)).use(PortableBackupCodec::decode)
        val available = availableMedia()
        val matches = backup.history.mapNotNull { row ->
            val video = available[row.media] ?: return@mapNotNull null
            if (row.duration > 0 && video.durationMs > 0 && kotlin.math.abs(row.duration - video.durationMs) > 2_000)
                return@mapNotNull null
            row.toEntity(video.uri.toString(), video.title)
        }
        // Never overwrite the local row, including one created while Android's file picker was open.
        val added = dao.insertRestoredPlayback(matches).count { it != -1L }
        preferences.applyPortableSettings(backup.settings)
        added to backup.history.size
    }
}
