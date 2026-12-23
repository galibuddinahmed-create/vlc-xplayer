package com.vlcxplayer.app.data.local

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import androidx.core.content.ContextCompat
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonArray
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import com.vlcxplayer.app.data.media.MediaStoreRepository
import com.vlcxplayer.app.data.media.StreamAddress
import com.vlcxplayer.app.data.media.VideoItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.InputStream

private const val MAX_ROWS = 500
private const val MAX_EXPORT_SCAN_ROWS = MAX_ROWS * 4
private const val MAX_STREAMS = 20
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
    val subtitleAppearance: SubtitleAppearance,
    val autoFetchOnlineSubtitles: Boolean = false,
    val autoFetchTitleFallback: Boolean = false,
    val useSeriesPlaybackDefaults: Boolean = false
) {
    companion object {
        fun from(settings: AppSettings) = with(settings) {
            PortableSettings(
                oledDarkMode, paletteId, autoMatchLocalSubtitles, subtitleLanguage,
                autoSyncOnDownload, hardwareAcceleration, isGridView, sortOrder.name, subtitleAppearance,
                autoFetchOnlineSubtitles, autoFetchTitleFallback, useSeriesPlaybackDefaults
            )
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

/** Kept out of toString and never logged: provider tokens and URLs can both carry credentials. */
internal class PortableExtras(
    val openSubtitlesKey: String? = null,
    val subDlKey: String? = null,
    val subtitleFolderUri: String? = null,
    val streams: List<StreamHistoryEntity> = emptyList()
) {
    val includesSecrets: Boolean get() = openSubtitlesKey != null || subDlKey != null || streams.isNotEmpty()
}

internal data class PortableBackup(
    val version: Int = 2,
    val settings: PortableSettings,
    val history: List<PortablePlayback>,
    val extras: PortableExtras? = null
)

internal class PortableImportResult(
    val addedVideos: Int, val totalVideos: Int, val addedStreams: Int,
    val needsFolderGrant: Boolean,
    val pendingHistoryCount: Int = 0
)

internal class PortableImportPending : IllegalStateException()

/** Explicit allowlist; even full export never contains platform grants, legacy private data, or subtitle files. */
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
                addProperty("autoFetchOnlineSubtitles", autoFetchOnlineSubtitles)
                addProperty("autoFetchTitleFallback", autoFetchTitleFallback)
                addProperty("useSeriesPlaybackDefaults", useSeriesPlaybackDefaults)
                add("subtitleAppearance", JsonObject().apply {
                    addProperty("textScalePct", subtitleAppearance.textScalePct)
                    addProperty("backgroundOpacityPct", subtitleAppearance.backgroundOpacityPct)
                    addProperty("bottomMarginPx", subtitleAppearance.bottomMarginPx)
                    addProperty("textColor", subtitleAppearance.textColor.name)
                })
            }
        })
        backup.extras?.let { extras ->
            add("extras", JsonObject().apply {
                extras.openSubtitlesKey?.let { addProperty("openSubtitlesKey", it) }
                extras.subDlKey?.let { addProperty("subDlKey", it) }
                extras.subtitleFolderUri?.let { addProperty("subtitleFolderUri", it) }
                add("streams", JsonArray().apply {
                    extras.streams.forEach { stream ->
                        add(JsonObject().apply {
                            addProperty("url", stream.url)
                            addProperty("addedAt", stream.addedAt)
                        })
                    }
                })
            })
        }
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
            val parsed = JsonParser.parseReader(reader)
            require(reader.peek() == JsonToken.END_DOCUMENT)
            require(parsed.isJsonObject) { "Expected JSON object" }
            parsed.asJsonObject
        }
        val version = root.number("version")
        require(version == 1L || version == 2L)
        require(version == 2L || !root.has("extras"))
        val s = root.requireObject("settings")
        val settings = PortableSettings(s.flag("oledDarkMode"), s.string("paletteId", 32)
            .also { require(it.matches(Regex("[A-Z0-9_]+"))) },
            s.flag("autoMatchLocalSubtitles"),
            s.string("subtitleLanguage", 3).also { require(it.matches(Regex("[a-z]{3}"))) },
            s.flag("autoSyncOnDownload"), s.flag("hardwareAcceleration"),
            s.flag("isGridView"), SortOrder.valueOf(s.string("sortOrder", 32)).name,
            s.optionalObject("subtitleAppearance")?.let { style ->
                SubtitleAppearance(
                    style.number("textScalePct").also { require(it in 75..160) }.toInt(),
                    style.number("backgroundOpacityPct").also { require(it in 0..100) }.toInt(),
                    style.number("bottomMarginPx").also { require(it in 0..160) }.toInt(),
                    style.optionalString("textColor", 20)?.let(SubtitleTextColor::valueOf) ?: SubtitleTextColor.WHITE
                )
            } ?: SubtitleAppearance(),
            autoFetchOnlineSubtitles = s.optionalFlag("autoFetchOnlineSubtitles") ?: false,
            autoFetchTitleFallback = s.optionalFlag("autoFetchTitleFallback") ?: false,
            useSeriesPlaybackDefaults = s.optionalFlag("useSeriesPlaybackDefaults") ?: false)
        val history = root.requireArray("history")
        require(history.size() <= MAX_ROWS)
        val rows = history.map { value ->
            val row = value.requireObject()
            val media = row.requireObject("media")
            val duration = row.number("duration")
            val position = row.number("position")
            val speed = row.requirePrimitive("speed").let {
                require(it.isNumber)
                it.asFloat.also { number -> require(number.isFinite()) }
            }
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
        val extras = root.optionalObject("extras")?.let { values ->
            val streams = values.optionalArray("streams") ?: JsonArray()
            require(streams.size() <= MAX_STREAMS)
            val parsed = streams.map { entry ->
                val stream = entry.requireObject()
                val address = requireNotNull(StreamAddress.parse(stream.string("url", 4096)))
                StreamHistoryEntity(address.url, address.label, stream.number("addedAt").also { require(it >= 0L) })
            }
            require(parsed.distinctBy { it.url }.size == parsed.size)
            val folder = values.optionalString("subtitleFolderUri", MAX_FOLDER_URI_LENGTH)
            require(folder == null || folder.startsWith("content://", ignoreCase = false))
            PortableExtras(values.optionalString("openSubtitlesKey", MAX_API_KEY_LENGTH),
                values.optionalString("subDlKey", MAX_API_KEY_LENGTH), folder, parsed)
        }
        return PortableBackup(version = version.toInt(), settings = settings, history = rows, extras = extras)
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

    private fun JsonElement.requireObject(): JsonObject {
        require(isJsonObject) { "Expected JSON object" }
        return asJsonObject
    }

    private fun JsonObject.requireObject(key: String): JsonObject {
        val element = get(key)
        require(element != null && element.isJsonObject) { "Expected object for $key" }
        return element.asJsonObject
    }

    private fun JsonObject.optionalObject(key: String): JsonObject? =
        if (has(key)) requireObject(key) else null

    private fun JsonObject.requireArray(key: String): JsonArray {
        val element = get(key)
        require(element != null && element.isJsonArray) { "Expected array for $key" }
        return element.asJsonArray
    }

    private fun JsonObject.optionalArray(key: String): JsonArray? =
        if (has(key)) requireArray(key) else null

    private fun JsonObject.requirePrimitive(key: String): JsonPrimitive {
        val element = get(key)
        require(element != null && element.isJsonPrimitive) { "Expected primitive for $key" }
        return element.asJsonPrimitive
    }

    private fun JsonObject.string(key: String, limit: Int): String = requirePrimitive(key).let {
        require(it.isString)
        it.asString.also { value -> require(value.isNotBlank() && value.length <= limit && value.none { char -> char.isISOControl() }) }
    }
    private fun JsonObject.optionalString(key: String, limit: Int): String? =
        if (has(key)) string(key, limit) else null

    private fun JsonObject.number(key: String): Long = requirePrimitive(key).let {
        require(it.isNumber)
        it.asString.toLongOrNull() ?: throw IllegalArgumentException("Invalid integer for $key")
    }
    private fun JsonObject.flag(key: String): Boolean = requirePrimitive(key).let {
        require(it.isBoolean)
        it.asBoolean
    }
    private fun JsonObject.optionalFlag(key: String): Boolean? =
        if (has(key)) flag(key) else null
}

internal class PortableBackupRepository(
    context: Context,
    private val dao: PlaybackStateDao,
    private val preferences: UserPreferences
) {
    private val appContext = context.applicationContext
    private val media = MediaStoreRepository(appContext)

    private fun hasFullVideoPermission(): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_VIDEO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return ContextCompat.checkSelfPermission(appContext, permission) == PackageManager.PERMISSION_GRANTED
    }

    private suspend fun loadAvailableMediaOrNull(): Map<PortableMediaKey, VideoItem>? = try {
        media.loadAllVideos()
            .filter { it.sizeBytes > 0 && it.displayName.isNotBlank() && it.displayName.length <= 512 &&
                it.displayName.none { char -> char.isISOControl() } }
            .groupBy { PortableMediaKey(it.displayName, it.sizeBytes) }
            .mapNotNull { (key, entries) -> entries.singleOrNull()?.let { key to it } }.toMap()
    } catch (_: SecurityException) {
        null
    } catch (_: IllegalStateException) {
        null
    }

    private suspend fun availableMedia(): Map<PortableMediaKey, VideoItem> =
        loadAvailableMediaOrNull().orEmpty()

    suspend fun exportTo(uri: Uri, includePrivateSettings: Boolean): Pair<Int, Int> = withContext(Dispatchers.IO) {
        val saved = preferences.settings.first()
        val byUri = availableMedia().entries.associateBy { it.value.uri.toString() }
        val history = dao.recentForPortableBackup(MAX_EXPORT_SCAN_ROWS).mapNotNull { state ->
            val media = byUri[state.uriString] ?: return@mapNotNull null
            val duration = state.durationMs.coerceAtLeast(0)
            val position = state.positionMs.coerceAtLeast(0).let { if (duration == 0L) it else it.coerceAtMost(duration) }
            PortablePlayback(media.key, position, duration, state.subtitleDelayMs.coerceIn(-MAX_OFFSET_MS, MAX_OFFSET_MS),
                state.audioDelayMs.coerceIn(-MAX_OFFSET_MS, MAX_OFFSET_MS),
                state.playbackSpeed.takeIf { it in 0.25f..4f } ?: 1f, state.lastPlayedAt.coerceAtLeast(0),
                state.completed, state.hasPlayed)
        }.take(MAX_ROWS)
        val extras = if (includePrivateSettings) {
            val openKey = saved.openSubtitlesApiKey.filterNot { it.isISOControl() }.trim()
                .takeIf { it.isNotEmpty() && it.length <= MAX_API_KEY_LENGTH }
            val subDlKey = saved.subDlApiKey.filterNot { it.isISOControl() }.trim()
                .takeIf { it.isNotEmpty() && it.length <= MAX_API_KEY_LENGTH }
            val folderUri = saved.localSubtitleFolderUri.filterNot { it.isISOControl() }.trim()
                .takeIf { it.isNotEmpty() && it.length <= MAX_FOLDER_URI_LENGTH && it.startsWith("content://", ignoreCase = false) }
            val streams = dao.streamsForPortableBackup(MAX_STREAMS)
                .mapNotNull { stream ->
                    if (stream.url.length > 4096) return@mapNotNull null
                    val parsed = StreamAddress.parse(stream.url) ?: return@mapNotNull null
                    StreamHistoryEntity(parsed.url, parsed.label, stream.addedAt.coerceAtLeast(0L))
                }
                .distinctBy { it.url }
                .take(MAX_STREAMS)
            PortableExtras(openKey, subDlKey, folderUri, streams)
        } else null
        val bytes = PortableBackupCodec.encode(PortableBackup(settings = PortableSettings.from(saved), history = history, extras = extras))
        // Do not write a backup the same version of Velo cannot validate.
        PortableBackupCodec.decode(bytes.inputStream())
        checkNotNull(appContext.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
        history.size to (extras?.streams?.size ?: 0)
    }

    suspend fun preview(uri: Uri): PortableBackup = withContext(Dispatchers.IO) {
        checkNotNull(appContext.contentResolver.openInputStream(uri)).use(PortableBackupCodec::decode)
    }

    suspend fun applyConfirmed(backup: PortableBackup, importExtras: Boolean): PortableImportResult =
        withContext(Dispatchers.IO) {
            importLock.withLock {
                val existingPending = preferences.pendingPortableImport()
                if (existingPending != null) {
                    val decoded = try {
                        PortableBackupCodec.decode(existingPending.byteInputStream(Charsets.UTF_8))
                    } catch (_: IllegalArgumentException) {
                        // Clear only on parse failure so future imports are not permanently blocked.
                        preferences.completePortableImport(existingPending)
                        null
                    }
                    if (decoded != null) finishPendingImport(existingPending, decoded)
                }
                val extras = backup.extras.takeIf { importExtras }
                val requestedFolder = extras?.subtitleFolderUri
                val grantedFolder = requestedFolder?.takeIf(::canReadFolder)
                val historyOnly = backup.copy(extras = extras?.let { PortableExtras(streams = it.streams) })
                val pending = PortableBackupCodec.encode(historyOnly).toString(Charsets.UTF_8)
                // The settings and idempotent Room-import intent commit in one DataStore edit.
                // If killed after that commit, startup or the next import can finish the same intent.
                preferences.stagePortableImport(backup.settings, extras, grantedFolder, pending)
                val (added, remaining) = try {
                    finishPendingImport(pending, historyOnly)
                } catch (cancel: kotlinx.coroutines.CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    throw PortableImportPending()
                }
                PortableImportResult(added.first, backup.history.size, added.second,
                    requestedFolder != null && grantedFolder == null,
                    pendingHistoryCount = remaining)
            }
        }

    suspend fun resumePendingImport(): Pair<Int, Int> = withContext(Dispatchers.IO) {
        importLock.withLock {
            val pending = preferences.pendingPortableImport() ?: return@withLock 0 to 0
            val backup = PortableBackupCodec.decode(pending.byteInputStream(Charsets.UTF_8))
            finishPendingImport(pending, backup).first
        }
    }

    private fun canReadFolder(raw: String): Boolean = runCatching {
        val uri = Uri.parse(raw)
        DocumentsContract.isTreeUri(uri) && appContext.contentResolver.persistedUriPermissions.any {
            it.uri == uri && it.isReadPermission
        }
    }.getOrDefault(false)

    private suspend fun finishPendingImport(pending: String, backup: PortableBackup): Pair<Pair<Int, Int>, Int> {
        val streams = backup.extras?.streams.orEmpty()
        if (backup.history.isEmpty()) {
            val result = dao.mergePortableHistory(emptyList(), streams)
            preferences.completePortableImport(pending)
            return result to 0
        }
        val available = loadAvailableMediaOrNull()
        val matches = if (available == null) emptyList() else backup.history.mapNotNull { row ->
            val video = available[row.media] ?: return@mapNotNull null
            if (row.duration > 0 && video.durationMs > 0 && kotlin.math.abs(row.duration - video.durationMs) > 2_000)
                return@mapNotNull null
            row.toEntity(video.uri.toString(), video.title)
        }
        // Never overwrite the local row, including one created while Android's file picker was open.
        val result = dao.mergePortableHistory(matches, streams)
        val hasFullPermission = hasFullVideoPermission()
        val unmatched = if (available == null) {
            backup.history
        } else if (!hasFullPermission) {
            backup.history.filter { it.media !in available }
        } else {
            emptyList()
        }
        if (unmatched.isEmpty()) {
            preferences.completePortableImport(pending)
            return result to 0
        }
        // Keep unmatched history rows until full video permission allows a complete MediaStore scan.
        if (unmatched.size != backup.history.size || streams.isNotEmpty()) {
            val remaining = PortableBackupCodec.encode(backup.copy(history = unmatched, extras = null))
                .toString(Charsets.UTF_8)
            preferences.replacePortableImport(pending, remaining)
        }
        return result to unmatched.size
    }

    private companion object {
        val importLock = Mutex()
    }
}
