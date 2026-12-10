package com.vlcxplayer.app.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.BrightnessHigh
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.vlcxplayer.app.data.media.Formatters
import com.vlcxplayer.app.data.subtitle.LocalSubtitleCandidate
import com.vlcxplayer.app.data.subtitle.OnlineSubtitleCandidate
import com.vlcxplayer.app.data.subtitle.SubtitleCue
import com.vlcxplayer.app.data.subtitle.TitleMatch
import com.vlcxplayer.app.player.ActiveSheet
import com.vlcxplayer.app.player.AspectMode
import com.vlcxplayer.app.player.PlayerUiState
import com.vlcxplayer.app.ui.theme.XHudScrim
import com.vlcxplayer.app.ui.theme.XOrange
import com.vlcxplayer.app.ui.theme.XOrangeBright
import com.vlcxplayer.app.ui.theme.XTextPrimary
import com.vlcxplayer.app.ui.theme.XTextSecondary
import kotlinx.coroutines.delay
import org.videolan.libvlc.util.VLCVideoLayout
import kotlin.math.abs

private enum class GestureMode { NONE, BRIGHTNESS, VOLUME, SEEK }

@Composable
fun PlayerScreen(
    state: PlayerUiState,
    onAttachVlcLayout: (VLCVideoLayout) -> Unit,
    onBack: () -> Unit,
    onToggleControls: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onSeekBy: (Long) -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onToggleLock: () -> Unit,
    onCycleAspectMode: () -> Unit,
    onToggleOrientation: () -> Unit,
    onEnterPip: () -> Unit,
    onOpenSheet: (ActiveSheet) -> Unit,
    onBrightnessDrag: (Float) -> Float, // returns new brightness 0..1
    onVolumeDrag: (Float) -> Int,       // returns new volume 0..200
    onSelectSubtitleTrack: (Int) -> Unit,
    onSelectLocalSubtitle: (LocalSubtitleCandidate) -> Unit,
    onPickLocalSubtitleFile: () -> Unit,
    onSubQueryChange: (String) -> Unit,
    onSubSeasonChange: (String) -> Unit,
    onSubEpisodeChange: (String) -> Unit,
    onSubLanguageChange: (String) -> Unit,
    onSearchSubtitlesOnline: (TitleMatch?) -> Unit,
    onDownloadAndAttachSubtitle: (OnlineSubtitleCandidate) -> Unit,
    onRunAutoCalibration: () -> Unit,
    onAdjustSubDelayBy: (Long) -> Unit,
    onResetSubDelay: () -> Unit,
    onHearAndSyncCue: (SubtitleCue) -> Unit,
    onBakeDelayIntoSrt: () -> Unit,
    onSelectAudioTrack: (Int) -> Unit,
    onAdjustAudioDelayBy: (Long) -> Unit,
    onSelectSpeed: (Float) -> Unit,
    onSelectAspectMode: (AspectMode) -> Unit,
    onSetSleepTimerMinutes: (Int?) -> Unit,
    onToggleHwDecoding: (Boolean) -> Unit
) {
    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    var gestureMode by remember { mutableStateOf(GestureMode.NONE) }
    var brightnessHudValue by remember { mutableFloatStateOf(0.5f) }
    var volumeHudValue by remember { mutableIntStateOf(100) }
    var seekStartPositionMs by remember { mutableLongStateOf(0L) }
    var seekDeltaMs by remember { mutableLongStateOf(0L) }
    var doubleTapFeedback by remember { mutableStateOf<String?>(null) }

    var isScrubbingSlider by remember { mutableStateOf(false) }
    var sliderPositionMs by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(doubleTapFeedback) {
        if (doubleTapFeedback != null) {
            delay(650L)
            doubleTapFeedback = null
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onSizeChanged { containerSize = it }
    ) {
        // 1. Official LibVLC Video Surface + Native Subtitle Rendering
        AndroidView(
            factory = { ctx ->
                VLCVideoLayout(ctx).also { onAttachVlcLayout(it) }
            },
            modifier = Modifier.fillMaxSize()
        )

        // 2. XPlayer-Style Touch Gesture Layer (Disabled in PiP or when a sheet is open)
        if (!state.isInPipMode && state.activeSheet == ActiveSheet.NONE) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(state.isLocked, state.positionMs, state.durationMs, containerSize) {
                        detectTapGestures(
                            onTap = { onToggleControls() },
                            onDoubleTap = { offset ->
                                if (state.isLocked) return@detectTapGestures
                                val w = containerSize.width.coerceAtLeast(1)
                                when {
                                    offset.x < w * 0.35f -> {
                                        onSeekBy(-10_000L)
                                        doubleTapFeedback = "« 10s"
                                    }
                                    offset.x > w * 0.65f -> {
                                        onSeekBy(10_000L)
                                        doubleTapFeedback = "10s »"
                                    }
                                    else -> onTogglePlayPause()
                                }
                            }
                        )
                    }
                    .pointerInput(state.isLocked, containerSize) {
                        detectDragGestures(
                            onDragStart = { startOffset ->
                                if (state.isLocked) {
                                    gestureMode = GestureMode.NONE
                                    return@detectDragGestures
                                }
                                seekStartPositionMs = state.positionMs
                                seekDeltaMs = 0L
                                gestureMode = GestureMode.NONE
                            },
                            onDragEnd = {
                                if (gestureMode == GestureMode.SEEK && seekDeltaMs != 0L) {
                                    onSeekTo((seekStartPositionMs + seekDeltaMs).coerceAtLeast(0L))
                                }
                                gestureMode = GestureMode.NONE
                                seekDeltaMs = 0L
                            },
                            onDragCancel = {
                                gestureMode = GestureMode.NONE
                                seekDeltaMs = 0L
                            },
                            onDrag = { change, dragAmount ->
                                if (state.isLocked) return@detectDragGestures
                                change.consume()
                                val w = containerSize.width.coerceAtLeast(1).toFloat()
                                val h = containerSize.height.coerceAtLeast(1).toFloat()

                                if (gestureMode == GestureMode.NONE) {
                                    if (abs(dragAmount.x) > abs(dragAmount.y) * 1.2f && abs(dragAmount.x) > 4f) {
                                        gestureMode = GestureMode.SEEK
                                    } else if (abs(dragAmount.y) > 4f) {
                                        gestureMode = if (change.position.x < w / 2f) {
                                            GestureMode.BRIGHTNESS
                                        } else {
                                            GestureMode.VOLUME
                                        }
                                    }
                                }

                                when (gestureMode) {
                                    GestureMode.BRIGHTNESS -> {
                                        val delta = -dragAmount.y / (h * 0.65f)
                                        brightnessHudValue = onBrightnessDrag(delta)
                                    }
                                    GestureMode.VOLUME -> {
                                        val delta = -dragAmount.y / (h * 0.65f)
                                        volumeHudValue = onVolumeDrag(delta)
                                    }
                                    GestureMode.SEEK -> {
                                        val deltaMs = ((dragAmount.x / w) * 90_000f).toLong()
                                        seekDeltaMs += deltaMs
                                    }
                                    GestureMode.NONE -> Unit
                                }
                            }
                        )
                    }
            )
        }

        // 3. Buffering Spinner
        if (state.isBuffering && !state.isInPipMode) {
            CircularProgressIndicator(
                color = XOrange,
                modifier = Modifier.align(Alignment.Center)
            )
        }

        // 4. Gesture HUD Overlays (Brightness / Volume / Scrub Seek / Double-Tap)
        if (gestureMode == GestureMode.BRIGHTNESS) {
            CenterHudPill(
                modifier = Modifier.align(Alignment.Center),
                icon = { Icon(Icons.Default.BrightnessHigh, contentDescription = null, tint = XOrangeBright) },
                text = "Brightness ${(brightnessHudValue * 100).toInt()}%",
                fraction = brightnessHudValue
            )
        } else if (gestureMode == GestureMode.VOLUME) {
            CenterHudPill(
                modifier = Modifier.align(Alignment.Center),
                icon = { Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = null, tint = if (volumeHudValue > 100) XOrange else XTextPrimary) },
                text = if (volumeHudValue > 100) "Boost ${volumeHudValue}%" else "Volume ${volumeHudValue}%",
                fraction = (volumeHudValue / 200f).coerceIn(0f, 1f)
            )
        } else if (gestureMode == GestureMode.SEEK) {
            val targetMs = (seekStartPositionMs + seekDeltaMs).coerceIn(0L, state.durationMs.coerceAtLeast(1L))
            val sign = if (seekDeltaMs >= 0) "+" else "-"
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .clip(RoundedCornerShape(14.dp))
                    .background(XHudScrim)
                    .padding(horizontal = 20.dp, vertical = 12.dp)
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = Formatters.formatDuration(targetMs),
                        color = Color.White,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "$sign${Formatters.formatDuration(abs(seekDeltaMs))}",
                        color = XOrangeBright,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        doubleTapFeedback?.let { label ->
            Box(
                modifier = Modifier
                    .align(if (label.startsWith("«")) Alignment.CenterStart else Alignment.CenterEnd)
                    .padding(horizontal = 42.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(XHudScrim)
                    .padding(horizontal = 18.dp, vertical = 10.dp)
            ) {
                Text(label, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
        }

        // Toast Feedback Pill (Aspect Mode / Auto-Sync / Lock)
        state.toastMessage?.let { msg ->
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 68.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(XHudScrim)
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Text(msg, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
        }

        // 5. Screen Lock Unlock Pill
        if (state.isLocked && state.controlsVisible && !state.isInPipMode) {
            IconButton(
                onClick = onToggleLock,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 20.dp)
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(XHudScrim)
            ) {
                Icon(Icons.Default.Lock, contentDescription = "Unlock Screen", tint = XOrange)
            }
        }

        // 6. Full XPlayer-Style Top + Bottom Controls Overlay
        AnimatedVisibility(
            visible = state.controlsVisible && !state.isLocked && !state.isInPipMode && state.activeSheet == ActiveSheet.NONE,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                // Top Gradient Bar
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(listOf(Color(0xCC000000), Color.Transparent))
                        )
                        .padding(horizontal = 12.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                    }
                    Text(
                        text = state.title,
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    // Subtitle + Online Search & Auto-Sync button (highlighted with orange dot when active)
                    IconButton(onClick = { onOpenSheet(ActiveSheet.SUBTITLES) }) {
                        Icon(
                            imageVector = Icons.Default.ClosedCaption,
                            contentDescription = "Subtitles & Auto-Sync",
                            tint = if (state.currentSubtitleTrackId != -1 || state.subtitleTool.activeExternalSrtPath != null) XOrangeBright else Color.White
                        )
                    }
                    IconButton(onClick = { onOpenSheet(ActiveSheet.AUDIO_TRACKS) }) {
                        Icon(Icons.Default.Audiotrack, contentDescription = "Audio Track", tint = Color.White)
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0x55000000))
                            .clickable { onOpenSheet(ActiveSheet.SPEED) }
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Speed, contentDescription = null, tint = XOrangeBright, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(3.dp))
                            Text("${state.playbackSpeed}x", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    IconButton(onClick = { onOpenSheet(ActiveSheet.MORE_OPTIONS) }) {
                        Icon(Icons.Default.MoreVert, contentDescription = "More", tint = Color.White)
                    }
                }

                // Bottom Gradient Bar (Seekbar + XPlayer Action Row)
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(listOf(Color.Transparent, Color(0xDD000000)))
                        )
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    val effectivePos = if (isScrubbingSlider) sliderPositionMs.toLong() else state.positionMs
                    val maxDuration = state.durationMs.coerceAtLeast(1L)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = Formatters.formatDuration(effectivePos),
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Slider(
                            value = effectivePos.coerceIn(0L, maxDuration).toFloat(),
                            onValueChange = {
                                isScrubbingSlider = true
                                sliderPositionMs = it
                            },
                            onValueChangeFinished = {
                                isScrubbingSlider = false
                                onSeekTo(sliderPositionMs.toLong())
                            },
                            valueRange = 0f..maxDuration.toFloat(),
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 10.dp),
                            colors = SliderDefaults.colors(
                                thumbColor = XOrange,
                                activeTrackColor = XOrange,
                                inactiveTrackColor = Color(0x55FFFFFF)
                            )
                        )
                        Text(
                            text = Formatters.formatDuration(state.durationMs),
                            color = XTextSecondary,
                            fontSize = 12.sp
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        // Left Utilities: Lock + PiP
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = onToggleLock) {
                                Icon(Icons.Default.LockOpen, contentDescription = "Lock Screen", tint = Color.White)
                            }
                            IconButton(onClick = onEnterPip) {
                                Icon(Icons.Default.PictureInPictureAlt, contentDescription = "Picture in Picture", tint = Color.White)
                            }
                        }

                        // Center Transport Controls
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            IconButton(onClick = onPrevious, enabled = state.hasPrevious) {
                                Icon(
                                    Icons.Default.SkipPrevious,
                                    contentDescription = "Previous",
                                    tint = if (state.hasPrevious) Color.White else Color(0x55FFFFFF),
                                    modifier = Modifier.size(28.dp)
                                )
                            }
                            IconButton(onClick = { onSeekBy(-10_000L) }) {
                                Icon(Icons.Default.FastRewind, contentDescription = "Rewind 10s", tint = Color.White, modifier = Modifier.size(28.dp))
                            }
                            IconButton(
                                onClick = onTogglePlayPause,
                                modifier = Modifier
                                    .size(54.dp)
                                    .clip(CircleShape)
                                    .background(XOrange)
                            ) {
                                Icon(
                                    imageVector = if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                    contentDescription = "Play/Pause",
                                    tint = Color.White,
                                    modifier = Modifier.size(34.dp)
                                )
                            }
                            IconButton(onClick = { onSeekBy(10_000L) }) {
                                Icon(Icons.Default.FastForward, contentDescription = "Forward 10s", tint = Color.White, modifier = Modifier.size(28.dp))
                            }
                            IconButton(onClick = onNext, enabled = state.hasNext) {
                                Icon(
                                    Icons.Default.SkipNext,
                                    contentDescription = "Next",
                                    tint = if (state.hasNext) Color.White else Color(0x55FFFFFF),
                                    modifier = Modifier.size(28.dp)
                                )
                            }
                        }

                        // Right Utilities: Aspect Ratio + Rotate
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = onCycleAspectMode) {
                                Icon(Icons.Default.AspectRatio, contentDescription = "Aspect Ratio", tint = Color.White)
                            }
                            IconButton(onClick = onToggleOrientation) {
                                Icon(Icons.Default.ScreenRotation, contentDescription = "Rotate Screen", tint = Color.White)
                            }
                        }
                    }
                }
            }
        }

        // 7. Bottom Sheets (Subtitles & Auto-Sync / Audio Tracks / Speed / More Options)
        if (state.activeSheet != ActiveSheet.NONE && !state.isInPipMode) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0x88000000))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { onOpenSheet(ActiveSheet.NONE) },
                contentAlignment = Alignment.BottomCenter
            ) {
                Box(
                    modifier = Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { /* consume click inside sheet */ }
                ) {
                    when (state.activeSheet) {
                        ActiveSheet.SUBTITLES -> SubtitleSearchAndSyncSheet(
                            state = state,
                            onClose = { onOpenSheet(ActiveSheet.NONE) },
                            onSelectSubtitleTrack = onSelectSubtitleTrack,
                            onSelectLocalSubtitle = onSelectLocalSubtitle,
                            onPickLocalSubtitleFile = onPickLocalSubtitleFile,
                            onQueryChange = onSubQueryChange,
                            onSeasonChange = onSubSeasonChange,
                            onEpisodeChange = onSubEpisodeChange,
                            onLanguageChange = onSubLanguageChange,
                            onSearchOnline = onSearchSubtitlesOnline,
                            onDownloadAndAttach = onDownloadAndAttachSubtitle,
                            onRunAutoCalibration = onRunAutoCalibration,
                            onAdjustDelayBy = onAdjustSubDelayBy,
                            onResetDelay = onResetSubDelay,
                            onHearAndSyncCue = onHearAndSyncCue,
                            onBakeDelayIntoSrt = onBakeDelayIntoSrt
                        )
                        ActiveSheet.AUDIO_TRACKS -> AudioTracksSheet(
                            state = state,
                            onSelectAudioTrack = onSelectAudioTrack,
                            onAdjustAudioDelayBy = onAdjustAudioDelayBy,
                            onClose = { onOpenSheet(ActiveSheet.NONE) }
                        )
                        ActiveSheet.SPEED -> PlaybackSpeedSheet(
                            currentSpeed = state.playbackSpeed,
                            onSelectSpeed = onSelectSpeed,
                            onClose = { onOpenSheet(ActiveSheet.NONE) }
                        )
                        ActiveSheet.MORE_OPTIONS -> MoreOptionsSheet(
                            state = state,
                            onSelectAspectMode = onSelectAspectMode,
                            onSetSleepTimerMinutes = onSetSleepTimerMinutes,
                            onToggleHwDecoding = onToggleHwDecoding,
                            onClose = { onOpenSheet(ActiveSheet.NONE) }
                        )
                        ActiveSheet.NONE -> Unit
                    }
                }
            }
        }
    }
}

@Composable
private fun CenterHudPill(
    modifier: Modifier = Modifier,
    icon: @Composable () -> Unit,
    text: String,
    fraction: Float
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(XHudScrim)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        icon()
        Text(text, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        Box(
            modifier = Modifier
                .width(120.dp)
                .height(5.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(Color(0x55FFFFFF))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction.coerceIn(0f, 1f))
                    .height(5.dp)
                    .background(XOrange)
            )
        }
    }
}
