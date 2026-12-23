package com.vlcxplayer.app.ui.player

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import kotlinx.coroutines.flow.StateFlow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vlcxplayer.app.player.AspectMode
import com.vlcxplayer.app.player.PlayerUiState
import com.vlcxplayer.app.ui.theme.LocalXColors
import com.vlcxplayer.app.ui.theme.AccentFill
import com.vlcxplayer.app.ui.theme.AccentText
import com.vlcxplayer.app.ui.theme.AccentTint
import com.vlcxplayer.app.ui.theme.XTextPrimary
import com.vlcxplayer.app.ui.theme.XTextSecondary
import java.util.Locale

@Composable
fun AudioTracksSheet(
    state: PlayerUiState,
    onSelectAudioTrack: (Int) -> Unit,
    onAdjustAudioDelayBy: (Long) -> Unit,
    onClose: () -> Unit
) {
    val colors = LocalXColors.current
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 460.dp)
            .border(0.75.dp, colors.border, RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)),
        color = colors.surface,
        shape = RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Audio Tracks & Sync", color = XTextPrimary, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                IconButton(onClick = onClose, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Default.Close, contentDescription = "Close", tint = XTextSecondary)
                }
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(vertical = 4.dp)
            ) {
                items(state.audioTracks.distinctBy { it.id }, key = { it.id }) { track ->
                    val selected = track.id == state.currentAudioTrackId
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(5.dp))
                            .background(if (selected) AccentTint else colors.surfaceElevated)
                            .border(0.75.dp, if (selected) AccentFill else colors.border, RoundedCornerShape(5.dp))
                            .clickable { onSelectAudioTrack(track.id) }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = track.name,
                            color = if (selected) AccentText else XTextPrimary,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                            fontSize = 14.sp
                        )
                        if (selected) {
                            Icon(Icons.Default.Check, contentDescription = null, tint = AccentText, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }

            HorizontalDivider(color = colors.border)

            val sign = if (state.audioDelayMs >= 0) "+" else ""
            Text("Audio Delay: ${sign}${state.audioDelayMs} ms", color = XTextSecondary, fontSize = 13.sp)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(-250L to "-250ms", -50L to "-50ms", 50L to "+50ms", 250L to "+250ms").forEach { (delta, lbl) ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(4.dp))
                            .background(colors.surfaceElevated)
                            .border(0.75.dp, colors.border, RoundedCornerShape(4.dp))
                            .clickable { onAdjustAudioDelayBy(delta) }
                            .padding(vertical = 9.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(lbl, color = XTextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}

@Composable
fun PlaybackSpeedSheet(
    currentSpeed: Float,
    onSelectSpeed: (Float) -> Unit,
    onClose: () -> Unit
) {
    val colors = LocalXColors.current
    val speeds = listOf(0.25f, 0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f)
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .border(0.75.dp, colors.border, RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)),
        color = colors.surface,
        shape = RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Playback Speed", color = XTextPrimary, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                IconButton(onClick = onClose, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Default.Close, contentDescription = "Close", tint = XTextSecondary)
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                speeds.take(4).forEach { spd ->
                    SpeedPill(spd, currentSpeed == spd, Modifier.weight(1f)) { onSelectSpeed(spd) }
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                speeds.drop(4).forEach { spd ->
                    SpeedPill(spd, currentSpeed == spd, Modifier.weight(1f)) { onSelectSpeed(spd) }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun SpeedPill(speed: Float, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = LocalXColors.current
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(5.dp))
            .background(if (selected) AccentFill else colors.surfaceElevated)
            .border(0.75.dp, if (selected) AccentFill else colors.border, RoundedCornerShape(5.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = "${speed}x",
            color = Color.White,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            fontSize = 13.sp
        )
    }
}

@Composable
fun MoreOptionsSheet(
    state: PlayerUiState,
    onSelectAspectMode: (AspectMode) -> Unit,
    onSetSleepTimerMinutes: (Int?) -> Unit,
    sleepRemaining: StateFlow<Int?>,
    onToggleBackgroundAudio: (Boolean) -> Unit,
    onToggleHwDecoding: (Boolean) -> Unit,
    onResetBrightness: () -> Unit,
    onSeekChapter: (Long) -> Unit,
    onClose: () -> Unit
) {
    val colors = LocalXColors.current
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .border(0.75.dp, colors.border, RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)),
        color = colors.surface,
        shape = RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)
    ) {
        Column(modifier = Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Player Options", color = XTextPrimary, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                IconButton(onClick = onClose, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Default.Close, contentDescription = "Close", tint = XTextSecondary)
                }
            }

            Text("Aspect Ratio & Crop", color = XTextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AspectMode.entries.take(3).forEach { mode ->
                    OptionChip(mode.label, state.aspectMode == mode, Modifier.weight(1f)) { onSelectAspectMode(mode) }
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AspectMode.entries.drop(3).forEach { mode ->
                    OptionChip(mode.label, state.aspectMode == mode, Modifier.weight(1f)) { onSelectAspectMode(mode) }
                }
            }

            HorizontalDivider(color = colors.border)

            val remaining by sleepRemaining.collectAsState()
            val sleepLabel = remaining?.let {
                "Sleep Timer (active: ${it / 60}m ${it % 60}s)"
            } ?: if (state.sleepAtEpisodeEnd) "Sleep Timer (end of video)" else "Sleep Timer"
            Text(sleepLabel, color = XTextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(null to "Off", 15 to "15m", 30 to "30m", 45 to "45m", 60 to "60m").forEach { (mins, lbl) ->
                    val active = !state.sleepAtEpisodeEnd && mins == state.sleepTimerSelectedMinutes
                    OptionChip(lbl, active, Modifier.weight(1f)) { onSetSleepTimerMinutes(mins) }
                }
            }

            OptionChip("End of video", state.sleepAtEpisodeEnd, Modifier.fillMaxWidth()) { onSetSleepTimerMinutes(0) }

            HorizontalDivider(color = colors.border)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Hardware Decoder (MediaCodec)", color = XTextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    val info = buildList {
                        if (state.videoWidth > 0 && state.videoHeight > 0) add("${state.videoWidth}×${state.videoHeight}")
                        state.videoFps?.let { add("${String.format(Locale.ROOT, "%.2f", it)} fps") }
                    }.joinToString(" • ")
                    if (info.isNotBlank()) {
                        Text("LibVLC Stream: $info", color = XTextSecondary, fontSize = 11.sp)
                    }
                }
                Spacer(Modifier.width(8.dp))
                Switch(
                    checked = state.hwDecodingEnabled,
                    onCheckedChange = onToggleHwDecoding,
                    colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = AccentFill)
                )
            }
            if (state.isSeekable && state.chapters.isNotEmpty()) {
                HorizontalDivider(color = colors.border)
                Text("Chapters", color = XTextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                state.chapters.forEach { chapter ->
                    OptionChip(chapter.title, false, Modifier.fillMaxWidth()) { onSeekChapter(chapter.startMs) }
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Background audio", color = XTextPrimary, fontSize = 14.sp)
                    Text("Keep this session playing with the screen off.", color = XTextSecondary, fontSize = 11.sp)
                }
                Switch(checked = state.backgroundAudio, onCheckedChange = onToggleBackgroundAudio)
            }
            OptionChip("Use system brightness", false, Modifier.fillMaxWidth(), onResetBrightness)
            Spacer(Modifier.height(6.dp))
        }
    }
}

@Composable
private fun OptionChip(label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = LocalXColors.current
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .background(if (selected) AccentFill else colors.surfaceElevated)
            .border(0.75.dp, if (selected) AccentFill else colors.border, RoundedCornerShape(4.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 9.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
}
