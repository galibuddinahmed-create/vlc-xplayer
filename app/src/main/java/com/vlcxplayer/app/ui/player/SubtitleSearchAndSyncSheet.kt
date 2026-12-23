package com.vlcxplayer.app.ui.player

import android.content.ActivityNotFoundException
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vlcxplayer.app.data.subtitle.LocalSubtitleCandidate
import com.vlcxplayer.app.data.subtitle.OnlineSubtitleCandidate
import com.vlcxplayer.app.data.subtitle.OnlineSubtitleSupport
import com.vlcxplayer.app.data.subtitle.SrtParser
import com.vlcxplayer.app.data.subtitle.SubtitleCue
import com.vlcxplayer.app.data.subtitle.SubtitleAssetStore
import com.vlcxplayer.app.data.subtitle.TitleMatch
import com.vlcxplayer.app.player.PlayerUiState
import com.vlcxplayer.app.ui.library.SUPPORTED_SUBTITLE_LANGUAGES
import com.vlcxplayer.app.ui.theme.LocalXColors
import com.vlcxplayer.app.ui.theme.SecondaryAccent
import com.vlcxplayer.app.ui.theme.XGreenSuccess
import com.vlcxplayer.app.ui.theme.AccentFill
import com.vlcxplayer.app.ui.theme.AccentText
import com.vlcxplayer.app.ui.theme.AccentTint
import com.vlcxplayer.app.ui.theme.XRedDanger
import com.vlcxplayer.app.ui.theme.XTextMuted
import com.vlcxplayer.app.ui.theme.XTextPrimary
import com.vlcxplayer.app.ui.theme.XTextSecondary

import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SubtitleSearchAndSyncSheet(
    state: PlayerUiState,
    currentPlaybackPosition: () -> Long,
    onClose: () -> Unit,
    onSelectSubtitleTrack: (Int) -> Unit,
    onSelectLocalSubtitle: (LocalSubtitleCandidate) -> Unit,
    onPickLocalSubtitleFile: () -> Unit,
    onQueryChange: (String) -> Unit,
    onSeasonChange: (String) -> Unit,
    onEpisodeChange: (String) -> Unit,
    onLanguageChange: (String) -> Unit,
    onSearchOnline: (TitleMatch?) -> Unit,
    onDownloadAndAttach: (OnlineSubtitleCandidate) -> Unit,
    onRunAutoCalibration: () -> Unit,
    onAdjustDelayBy: (Long) -> Unit,
    onResetDelay: () -> Unit,
    onHearAndSyncCue: (SubtitleCue, Long) -> Unit,
    onBakeDelayIntoSrt: () -> Unit
) {
    val colors = LocalXColors.current
    val tabs = listOf(0, 1, 2)
    val initialTab = if (state.subtitleTool.activeExternalSrtPath != null ||
        state.subtitleTool.localMatches.isNotEmpty()
    ) 0 else 1
    var activeTab by remember(state.uriString) { mutableIntStateOf(initialTab) }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 540.dp)
            .border(0.75.dp, colors.border, RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)),
        color = colors.surface,
        shape = RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Subtitles & Auto-Sync", color = XTextPrimary, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                IconButton(onClick = onClose, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.Close, contentDescription = "Close", tint = XTextSecondary)
                }
            }

            if (state.subtitleTool.activeExternalSrtPath != null) {
                SubtitleExportButton(
                    path = state.subtitleTool.activeExternalSrtPath,
                    sourceName = state.subtitleTool.activeExternalSrtName
                )
            }

            TabRow(
                selectedTabIndex = tabs.indexOf(activeTab),
                containerColor = colors.surface,
                contentColor = AccentText,
                indicator = { tabPositions ->
                    TabRowDefaults.SecondaryIndicator(
                        modifier = Modifier.tabIndicatorOffset(tabPositions[tabs.indexOf(activeTab)]),
                        color = AccentText
                    )
                },
                divider = { HorizontalDivider(thickness = 0.5.dp, color = colors.border) }
            ) {
                tabs.forEach { tab ->
                    Tab(
                        selected = activeTab == tab,
                        onClick = { activeTab = tab },
                        text = { Text(listOf("On Device", "Online Search", "Auto-Calibrate")[tab], fontSize = 12.sp) },
                        selectedContentColor = AccentText,
                        unselectedContentColor = XTextSecondary
                    )
                }
            }

            key(state.uriString, activeTab) {
                when (activeTab) {
                    0 -> TracksAndLocalTab(
                        state = state,
                        onSelectTrack = onSelectSubtitleTrack,
                        onSelectLocalSubtitle = onSelectLocalSubtitle,
                        onPickLocalFile = onPickLocalSubtitleFile
                    )
                    1 -> OnlineSearchTab(
                        state = state,
                        onQueryChange = onQueryChange,
                        onSeasonChange = onSeasonChange,
                        onEpisodeChange = onEpisodeChange,
                        onLanguageChange = onLanguageChange,
                        onSearch = onSearchOnline,
                        onDownloadAndAttach = onDownloadAndAttach
                    )
                    2 -> AutoCalibrateTab(
                        state = state,
                        currentPlaybackPosition = currentPlaybackPosition,
                        onRunAutoCalibration = onRunAutoCalibration,
                        onAdjustDelayBy = onAdjustDelayBy,
                        onResetDelay = onResetDelay,
                        onHearAndSyncCue = onHearAndSyncCue,
                        onBakeDelayIntoSrt = onBakeDelayIntoSrt
                    )
                }
            }
        }
    }
}

@Composable
private fun SubtitleExportButton(path: String, sourceName: String?) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var pendingSource by rememberSaveable { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val source = pendingSource
        pendingSource = null
        if (source != null && uri != null) {
            saving = true
            scope.launch {
                val saved = withContext(Dispatchers.IO + NonCancellable) {
                    runCatching {
                        val file = SubtitleAssetStore(context.filesDir).exportSource(source) ?: return@runCatching false
                        // Read before opening the destination; this action never changes the in-app copy.
                        val bytes = file.inputStream().use { SrtParser.readSubtitle(it) }
                        context.contentResolver.openOutputStream(uri, "w")?.use { it.write(bytes) } ?: return@runCatching false
                        true
                    }.getOrDefault(false)
                }
                saving = false
                Toast.makeText(context, if (saved) "Subtitle copy saved" else "Couldn’t save the subtitle copy", Toast.LENGTH_SHORT).show()
            }
        }
    }
    TextButton(
        onClick = {
            val ext = File(path).extension
            val clean = sourceName.orEmpty().substringAfterLast('/').substringAfterLast('\\')
                .substringBeforeLast('.').replace(Regex("""[^\p{L}\p{N}._ -]"""), "_").trim('.', ' ').take(100)
            val base = clean.ifBlank { "Subtitle" }
            val suggestedName = if (ext.isNotBlank()) "$base.$ext" else base
            pendingSource = path
            try {
                export.launch(suggestedName)
            } catch (_: ActivityNotFoundException) {
                pendingSource = null
                Toast.makeText(context, "No file picker app available", Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {
                pendingSource = null
                Toast.makeText(context, "Couldn’t open the file picker", Toast.LENGTH_SHORT).show()
            }
        },
        enabled = pendingSource == null && !saving,
        modifier = Modifier.padding(horizontal = 12.dp)
    ) {
        Text(if (saving) "Saving copy…" else "Save a subtitle copy…", color = AccentText, fontSize = 12.sp)
    }
}

@Composable
private fun TracksAndLocalTab(
    state: PlayerUiState,
    onSelectTrack: (Int) -> Unit,
    onSelectLocalSubtitle: (LocalSubtitleCandidate) -> Unit,
    onPickLocalFile: () -> Unit
) {
    val colors = LocalXColors.current
    val localMatches = state.subtitleTool.localMatches.filterNot {
        it.uri.toString() == state.subtitleTool.activeLocalUri
    }
    var expanded by remember(state.uriString, state.subtitleTool.activeLocalUri) { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            OutlinedButton(
                onClick = onPickLocalFile,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(5.dp)
            ) {
                Icon(Icons.Default.FolderOpen, contentDescription = null, tint = AccentText)
                Spacer(Modifier.width(8.dp))
                Text("Browse .SRT / .ASS / .VTT File", color = XTextPrimary, fontSize = 13.sp)
            }
        }

        if (localMatches.isNotEmpty()) {
            item {
                OutlinedButton(
                    onClick = { expanded = !expanded },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(5.dp)
                ) {
                    Text(if (expanded) "Hide suggestions" else "Other subtitle files (${localMatches.size})",
                        color = AccentText, fontSize = 13.sp)
                }
            }
            if (expanded) items(localMatches, key = { it.uri.toString() }) { local ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(5.dp))
                        .background(colors.surfaceElevated)
                        .border(0.75.dp, colors.border, RoundedCornerShape(5.dp))
                        .clickable { onSelectLocalSubtitle(local) }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Subtitles,
                        contentDescription = null,
                        tint = XTextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = local.fileName,
                            color = XTextPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = local.matchReason + if (local.folderPath.isNotBlank()) " • ${local.folderPath}" else "",
                            color = XTextSecondary,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        item {
            Spacer(Modifier.height(2.dp))
            Text(
                text = "EMBEDDED & LOADED TRACKS",
                color = XTextMuted,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp
            )
        }
        item {
            TrackRow(
                label = "Disable Subtitles",
                selected = state.currentSubtitleTrackId == -1 && state.subtitleTool.activeExternalSrtPath == null,
                onClick = { onSelectTrack(-1) }
            )
        }
        items(state.subtitleTracks.filter { it.id >= 0 }.distinctBy { it.id }) { track ->
            val selected = track.id == state.currentSubtitleTrackId
            val sourceName = state.subtitleTool.activeExternalSrtName.takeIf {
                selected && state.subtitleTool.activeExternalSrtPath != null
            }
            TrackRow(
                label = sourceName ?: track.name,
                selected = selected,
                onClick = { if (!selected) onSelectTrack(track.id) }
            )
        }
    }
}

@Composable
private fun OnlineSearchTab(
    state: PlayerUiState,
    onQueryChange: (String) -> Unit,
    onSeasonChange: (String) -> Unit,
    onEpisodeChange: (String) -> Unit,
    onLanguageChange: (String) -> Unit,
    onSearch: (TitleMatch?) -> Unit,
    onDownloadAndAttach: (OnlineSubtitleCandidate) -> Unit
) {
    val colors = LocalXColors.current
    val subState = state.subtitleTool
    var langExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedTextField(
                value = subState.query,
                onValueChange = onQueryChange,
                placeholder = { Text("Movie or TV Show title...", color = XTextMuted, fontSize = 12.sp) },
                singleLine = true,
                modifier = Modifier.weight(1f),
                colors = compactFieldColors()
            )
            OutlinedTextField(
                value = subState.seasonInput,
                onValueChange = { onSeasonChange(it.filter { ch -> ch.isDigit() }.take(2)) },
                placeholder = { Text("S", color = XTextMuted, fontSize = 12.sp) },
                singleLine = true,
                modifier = Modifier.width(50.dp),
                colors = compactFieldColors()
            )
            OutlinedTextField(
                value = subState.episodeInput,
                onValueChange = { onEpisodeChange(it.filter { ch -> ch.isDigit() }.take(3)) },
                placeholder = { Text("E", color = XTextMuted, fontSize = 12.sp) },
                singleLine = true,
                modifier = Modifier.width(54.dp),
                colors = compactFieldColors()
            )
            Box {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(colors.surfaceElevated)
                        .border(0.75.dp, colors.border, RoundedCornerShape(5.dp))
                        .clickable { langExpanded = true }
                        .padding(horizontal = 10.dp, vertical = 14.dp)
                ) {
                    Text(subState.languageIso3.uppercase(Locale.ROOT), color = AccentText, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
                DropdownMenu(
                    expanded = langExpanded,
                    onDismissRequest = { langExpanded = false },
                    modifier = Modifier.background(colors.surfaceElevated)
                ) {
                    SUPPORTED_SUBTITLE_LANGUAGES.forEach { (code, name) ->
                        DropdownMenuItem(
                            text = { Text("$name ($code)", color = XTextPrimary, fontSize = 13.sp) },
                            onClick = {
                                onLanguageChange(code)
                                langExpanded = false
                            }
                        )
                    }
                }
            }
            Button(
                onClick = { onSearch(null) },
                colors = ButtonDefaults.buttonColors(containerColor = AccentFill),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                shape = RoundedCornerShape(5.dp)
            ) {
                Icon(Icons.Default.Search, contentDescription = "Search", modifier = Modifier.size(18.dp))
            }
        }

        if (subState.titleMatches.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(subState.titleMatches) { match ->
                    val isSelected = match.imdbId == subState.selectedTitle?.imdbId
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(if (isSelected) AccentTint else colors.surfaceElevated)
                            .border(
                                width = 0.75.dp,
                                color = if (isSelected) AccentFill else colors.border,
                                shape = RoundedCornerShape(4.dp)
                            )
                            .clickable { onSearch(match) }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = "${match.title}${match.year?.let { " ($it)" } ?: ""}",
                            color = if (isSelected) AccentText else XTextSecondary,
                            fontSize = 11.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                }
            }
        }

        if (subState.isSearching || subState.isDownloading || subState.isCalibrating) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CircularProgressIndicator(color = AccentText, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                Text(text = subState.statusMessage ?: "Working...", color = SecondaryAccent, fontSize = 12.sp)
            }
        } else if (subState.errorMessage != null) {
            Text(subState.errorMessage, color = XRedDanger, fontSize = 12.sp)
        } else if (subState.statusMessage != null) {
            Text(subState.statusMessage, color = XGreenSuccess, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        }

        val keyedCandidates = remember(subState.candidates) {
            val seen = mutableMapOf<String, Int>()
            subState.candidates.map { candidate ->
                val baseKey = onlineCandidateKey(candidate)
                val count = seen.getOrDefault(baseKey, 0)
                seen[baseKey] = count + 1
                val uniqueKey = if (count == 0) baseKey else "$baseKey#$count"
                uniqueKey to candidate
            }
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .heightIn(max = 280.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(bottom = 14.dp)
        ) {
            items(keyedCandidates, key = { it.first }) { (_, candidate) ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .background(colors.surfaceElevated)
                        .border(0.75.dp, colors.border, RoundedCornerShape(6.dp))
                        .clickable { onDownloadAndAttach(candidate) }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = candidate.releaseName.ifBlank { candidate.fileName },
                            color = XTextPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(4.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            BadgePill(text = candidate.provider, bg = colors.bg, fg = SecondaryAccent)
                            if (candidate.isHashMatch) {
                                BadgePill(text = "EXACT HASH", bg = Color(0x3334D399), fg = XGreenSuccess)
                            }
                            if (candidate.fps != null) {
                                BadgePill(text = "${String.format(Locale.ROOT, "%.2f", candidate.fps)} fps", bg = colors.bg, fg = XTextSecondary)
                            }
                            if (candidate.matchReason.isNotBlank() && candidate.matchReason != candidate.provider) {
                                Text(
                                    text = candidate.matchReason,
                                    color = AccentText,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    Icon(
                        imageVector = Icons.Default.CloudDownload,
                        contentDescription = "Download & Apply",
                        tint = AccentText,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun AutoCalibrateTab(
    state: PlayerUiState,
    currentPlaybackPosition: () -> Long,
    onRunAutoCalibration: () -> Unit,
    onAdjustDelayBy: (Long) -> Unit,
    onResetDelay: () -> Unit,
    onHearAndSyncCue: (SubtitleCue, Long) -> Unit,
    onBakeDelayIntoSrt: () -> Unit
) {
    val colors = LocalXColors.current
    val subState = state.subtitleTool

    val cues = subState.activeSrtCues
    val path = subState.activeExternalSrtPath
    val isSrt = path?.substringAfterLast('.')?.equals("srt", ignoreCase = true) == true
    val canAnalyze = path != null && cues.isNotEmpty()
    var capturedPosition by remember(state.uriString, path, cues) { mutableStateOf(currentPlaybackPosition()) }
    var capturedDelay by remember(state.uriString, path, cues) { mutableStateOf(state.subtitleDelayMs) }
    val nearbyCues = remember(cues, capturedPosition, capturedDelay) {
        nearbyDialogue(cues, capturedPosition, capturedDelay)
    }

    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(6.dp))
                    .background(colors.surfaceElevated)
                    .border(0.75.dp, colors.border, RoundedCornerShape(6.dp))
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Audio-VAD & FPS Auto-Calibration",
                        color = XTextPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp
                    )
                    Text(
                        text = when {
                            path == null -> "Load an external subtitle first."
                            !canAnalyze -> "No dialogue could be read from this subtitle. You can still adjust the delay below."
                            isSrt -> "Analyzes video speech and FPS drift to align the subtitle."
                            else -> "Analyzes video speech to adjust playback delay without changing subtitle styling."
                        },
                        color = XTextSecondary,
                        fontSize = 11.sp
                    )
                }
                Spacer(Modifier.width(10.dp))
                Button(
                    onClick = onRunAutoCalibration,
                    enabled = canAnalyze && !subState.isCalibrating,
                    colors = ButtonDefaults.buttonColors(containerColor = AccentFill),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    shape = RoundedCornerShape(5.dp)
                ) {
                    if (subState.isCalibrating) {
                        CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                    } else {
                        Icon(Icons.Default.AutoFixHigh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Auto Sync", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        subState.lastCalibration?.let { cal ->
            val applied = cal.confidencePercent > 0 || cal.calibratedFile != null
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(4.dp))
                        .background(if (applied) Color(0x2234D399) else colors.border)
                        .padding(horizontal = 10.dp, vertical = 7.dp)
                ) {
                    Text(cal.summary, color = if (applied) XGreenSuccess else XTextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Tune, contentDescription = null, tint = AccentText, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    val sign = if (state.subtitleDelayMs >= 0) "+" else ""
                    Text(
                        text = "Delay: ${sign}${state.subtitleDelayMs} ms",
                        color = XTextPrimary,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (state.subtitleDelayMs != 0L) {
                        SmallChipButton("Reset", onResetDelay)
                        if (isSrt && canAnalyze) {
                            SmallChipButton("Save to SRT", onBakeDelayIntoSrt, highlight = true)
                        }
                    }
                }
            }
        }
        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DelayStepButton("-500ms", Modifier.weight(1f)) { onAdjustDelayBy(-500L) }
                DelayStepButton("-100ms", Modifier.weight(1f)) { onAdjustDelayBy(-100L) }
                DelayStepButton("+100ms", Modifier.weight(1f)) { onAdjustDelayBy(100L) }
                DelayStepButton("+500ms", Modifier.weight(1f)) { onAdjustDelayBy(500L) }
            }
        }
        item { HorizontalDivider(color = colors.border) }

        item {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Default.Hearing, contentDescription = null, tint = SecondaryAccent, modifier = Modifier.size(16.dp))
                Text(
                    text = "Hear & Sync",
                    color = SecondaryAccent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                if (nearbyCues.isNotEmpty()) {
                    SmallChipButton("Capture now", {
                        capturedPosition = currentPlaybackPosition()
                        capturedDelay = state.subtitleDelayMs
                    })
                }
            }
            Text(
                text = if (nearbyCues.isEmpty()) "Load an external subtitle with readable dialogue to use Hear & Sync."
                    else "Pick the line you heard at ${SrtParser.formatSrtTime(capturedPosition).substringBefore(',')}, or capture the current moment.",
                color = XTextMuted,
                fontSize = 12.sp
            )
        }
        items(nearbyCues) { cue ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(4.dp))
                    .background(colors.bg)
                    .border(0.5.dp, colors.border, RoundedCornerShape(4.dp))
                    .clickable { onHearAndSyncCue(cue, capturedPosition) }
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = SrtParser.formatSrtTime(cue.startMs).substringBefore(','),
                    color = AccentText,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = cue.text.replace('\n', ' '),
                    color = XTextPrimary,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun TrackRow(label: String, selected: Boolean, onClick: () -> Unit) {
    val colors = LocalXColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(5.dp))
            .background(if (selected) AccentTint else colors.surfaceElevated)
            .border(0.75.dp, if (selected) AccentFill else colors.border, RoundedCornerShape(5.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            color = if (selected) AccentText else XTextPrimary,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            fontSize = 14.sp
        )
        if (selected) {
            Icon(Icons.Default.Check, contentDescription = "Selected", tint = AccentText, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun BadgePill(text: String, bg: Color, fg: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(3.dp))
            .background(bg)
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(text, color = fg, fontSize = 10.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun SmallChipButton(label: String, onClick: () -> Unit, highlight: Boolean = false) {
    val colors = LocalXColors.current
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(if (highlight) AccentFill else colors.surfaceElevated)
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 5.dp)
    ) {
        Text(label, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun DelayStepButton(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val colors = LocalXColors.current
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .background(colors.surfaceElevated)
            .border(0.75.dp, colors.border, RoundedCornerShape(4.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 9.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = XTextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

private val subtitleExtRegex = Regex("""(?i)\.(srt|ass|ssa|vtt|sbv|sub|ttml|dfxp|zip)$""")
private val nonWordRegex = Regex("""[^\p{L}\p{N}]+""")

private fun normalizedSubtitleName(text: String): String =
    text.replace(subtitleExtRegex, "")
        .lowercase(Locale.ROOT)
        .replace(nonWordRegex, " ")
        .trim()

private fun onlineCandidateKey(candidate: OnlineSubtitleCandidate): String {
    val name = normalizedSubtitleName(candidate.fileName)
    val release = normalizedSubtitleName(candidate.releaseName)
    return if (name.isBlank() || release.isBlank() ||
        release in setOf("subtitle", "subtitles", "english") || candidate.nameInferred
    ) {
        "${candidate.provider}:${candidate.id}:${candidate.fileName}"
    } else {
        listOf(
            name,
            release,
            OnlineSubtitleSupport.languageKey(candidate.language),
            candidate.forced,
            candidate.hearingImpaired,
            candidate.aiTranslated,
            candidate.fps?.let { kotlin.math.round(it * 100) }
        ).joinToString("|")
    }
}

@Composable
private fun compactFieldColors(): androidx.compose.material3.TextFieldColors {
    val colors = LocalXColors.current
    return OutlinedTextFieldDefaults.colors(
        focusedBorderColor = AccentFill,
        unfocusedBorderColor = colors.border,
        focusedTextColor = XTextPrimary,
        unfocusedTextColor = XTextPrimary,
        cursorColor = AccentText,
        focusedContainerColor = colors.bg,
        unfocusedContainerColor = colors.bg
    )
}
