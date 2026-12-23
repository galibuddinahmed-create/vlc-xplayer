package com.vlcxplayer.app.ui.player

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.offset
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
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.zIndex
import com.vlcxplayer.app.data.media.Formatters
import com.vlcxplayer.app.data.subtitle.LocalSubtitleCandidate
import com.vlcxplayer.app.data.subtitle.OnlineSubtitleCandidate
import com.vlcxplayer.app.data.subtitle.SubtitleCue
import com.vlcxplayer.app.data.subtitle.TitleMatch
import com.vlcxplayer.app.player.ActiveSheet
import com.vlcxplayer.app.player.AspectMode
import com.vlcxplayer.app.player.PlayerUiState
import com.vlcxplayer.app.ui.theme.SecondaryAccent
import com.vlcxplayer.app.ui.theme.XGlassBorder
import com.vlcxplayer.app.ui.theme.XGlassPill
import com.vlcxplayer.app.ui.theme.XHudScrim
import com.vlcxplayer.app.ui.theme.AccentFill
import com.vlcxplayer.app.ui.theme.AccentText
import com.vlcxplayer.app.ui.theme.XTextPrimary
import com.vlcxplayer.app.ui.theme.XTextSecondary
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import org.videolan.libvlc.util.VLCVideoLayout
import kotlin.math.abs

internal enum class GestureMode { NONE, BRIGHTNESS, VOLUME, SEEK }

internal fun shouldShowCenterTransport(upNextInSeconds: Int?, gestureMode: GestureMode): Boolean =
    upNextInSeconds == null && gestureMode == GestureMode.NONE

internal fun shouldUseCompactUpNext(
    isLocked: Boolean,
    activeSheet: ActiveSheet,
    gestureMode: GestureMode
): Boolean = isLocked || activeSheet != ActiveSheet.NONE || gestureMode != GestureMode.NONE

internal fun isInsideSystemGestureEdge(
    x: Float,
    y: Float,
    width: Float,
    height: Float,
    topMarginPx: Float,
    bottomMarginPx: Float,
    sideMarginPx: Float
): Boolean {
    if (width <= 0f || height <= 0f) return false
    return y < topMarginPx ||
        y > height - bottomMarginPx ||
        x < sideMarginPx ||
        x > width - sideMarginPx
}

@Composable
fun PlayerScreen(
    state: PlayerUiState,
    playbackPosition: StateFlow<Long>,
    sleepRemaining: StateFlow<Int?>,
    onAttachVlcLayout: (VLCVideoLayout) -> Unit,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onToggleControls: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekTo: (Long, Long) -> Unit,
    onSeekBy: (Long, Long) -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onCancelUpNext: () -> Unit,
    onToggleLock: () -> Unit,
    onCycleAspectMode: () -> Unit,
    onToggleOrientation: () -> Unit,
    onEnterPip: () -> Unit,
    onOpenSheet: (ActiveSheet) -> Unit,
    onBrightnessGestureStart: () -> Unit,
    onBrightnessDrag: (Float) -> Float,
    onResetBrightness: () -> Unit,
    onVolumeGestureStart: () -> Unit,
    onVolumeDrag: (Float) -> Int,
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
    onHearAndSyncCue: (SubtitleCue, Long) -> Unit,
    onBakeDelayIntoSrt: () -> Unit,
    onSelectAudioTrack: (Int) -> Unit,
    onAdjustAudioDelayBy: (Long) -> Unit,
    onSelectSpeed: (Float) -> Unit,
    onSelectAspectMode: (AspectMode) -> Unit,
    onSetSleepTimerMinutes: (Int?) -> Unit,
    onToggleBackgroundAudio: (Boolean) -> Unit,
    onToggleHwDecoding: (Boolean) -> Unit,
    onScrubbingChange: (Boolean) -> Unit = {}
) {
    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    var gestureMode by remember(state.mediaToken) { mutableStateOf(GestureMode.NONE) }
    var brightnessHudValue by remember { mutableFloatStateOf(0.5f) }
    var volumeHudValue by remember { mutableIntStateOf(100) }
    var seekStartPositionMs by remember(state.mediaToken) { mutableLongStateOf(0L) }
    var seekDeltaMs by remember(state.mediaToken) { mutableLongStateOf(0L) }
    var pendingGestureX by remember(state.mediaToken) { mutableFloatStateOf(0f) }
    var pendingGestureY by remember(state.mediaToken) { mutableFloatStateOf(0f) }
    var ignoreCurrentDrag by remember(state.mediaToken) { mutableStateOf(false) }
    var doubleTapFeedback by remember(state.mediaToken) { mutableStateOf<String?>(null) }
    var doubleTapSide by remember(state.mediaToken) { mutableIntStateOf(0) }
    var doubleTapAccumSec by remember(state.mediaToken) { mutableIntStateOf(0) }
    var doubleTapSeq by remember(state.mediaToken) { mutableIntStateOf(0) }

    var isScrubbingSlider by remember(state.mediaToken) { mutableStateOf(false) }
    var sliderPositionMs by remember(state.mediaToken) { mutableFloatStateOf(0f) }

    // Restart gesture recognition only when the media identity changes, never on time ticks.
    val latestState by rememberUpdatedState(state)
    val latestContainerSize by rememberUpdatedState(containerSize)
    val latestToggleControls by rememberUpdatedState(onToggleControls)
    val latestTogglePlayPause by rememberUpdatedState(onTogglePlayPause)
    val latestSeekBy by rememberUpdatedState(onSeekBy)
    val latestSeekTo by rememberUpdatedState(onSeekTo)
    val latestBrightnessGestureStart by rememberUpdatedState(onBrightnessGestureStart)
    val latestVolumeGestureStart by rememberUpdatedState(onVolumeGestureStart)
    val latestBrightnessDrag by rememberUpdatedState(onBrightnessDrag)
    val latestVolumeDrag by rememberUpdatedState(onVolumeDrag)
    val latestOnScrubbingChange by rememberUpdatedState(onScrubbingChange)

    val canSeek = state.isSeekable && state.durationMs > 0L
    BackHandler(enabled = !state.isInPipMode, onBack = onBack)

    LaunchedEffect(doubleTapSeq) {
        if (doubleTapFeedback != null) {
            delay(750L)
            doubleTapFeedback = null
            doubleTapSide = 0
            doubleTapAccumSec = 0
        }
    }

    LaunchedEffect(state.isInPipMode, state.activeSheet, state.errorMessage, state.isLocked) {
        if (state.isInPipMode || state.activeSheet != ActiveSheet.NONE || state.errorMessage != null || state.isLocked) {
            gestureMode = GestureMode.NONE
            seekDeltaMs = 0L
            doubleTapFeedback = null
            doubleTapSide = 0
            doubleTapAccumSec = 0
        }
    }

    LaunchedEffect(state.controlsVisible, state.isLocked, state.isInPipMode, state.activeSheet, state.errorMessage, canSeek) {
        if ((!state.controlsVisible || state.isLocked || state.isInPipMode ||
                state.activeSheet != ActiveSheet.NONE || state.errorMessage != null || !canSeek) &&
            isScrubbingSlider
        ) {
            isScrubbingSlider = false
            latestOnScrubbingChange(false)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onSizeChanged { containerSize = it }
    ) {
        // 1. Official LibVLC Surface + Native Subtitle Renderer
        AndroidView(
            factory = { ctx ->
                VLCVideoLayout(ctx).also { onAttachVlcLayout(it) }
            },
            modifier = Modifier.fillMaxSize()
        )

        // 2. Stable Gesture Layer (Never cancelled by time ticks!)
        if (!state.isInPipMode && state.activeSheet == ActiveSheet.NONE && state.errorMessage == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(state.mediaToken) {
                        detectTapGestures(
                            onTap = { offset ->
                                val w = latestContainerSize.width.coerceAtLeast(1)
                                val tapSide = when {
                                    offset.x < w * 0.34f -> -1
                                    offset.x > w * 0.66f -> 1
                                    else -> 0
                                }
                                if (!latestState.isLocked &&
                                    doubleTapFeedback != null &&
                                    tapSide != 0 &&
                                    tapSide == doubleTapSide &&
                                    latestState.mediaToken == state.mediaToken &&
                                    latestState.isSeekable &&
                                    latestState.durationMs > 0L
                                ) {
                                    latestSeekBy(tapSide * 10_000L, state.mediaToken)
                                    doubleTapAccumSec += 10
                                    doubleTapFeedback = if (tapSide < 0) "−${doubleTapAccumSec}s" else "+${doubleTapAccumSec}s"
                                    doubleTapSeq++
                                } else {
                                    latestToggleControls()
                                }
                            },
                            onDoubleTap = { offset ->
                                if (latestState.mediaToken != state.mediaToken) return@detectTapGestures
                                if (latestState.isLocked) {
                                    latestToggleControls()
                                    return@detectTapGestures
                                }
                                val w = latestContainerSize.width.coerceAtLeast(1)
                                when {
                                    offset.x < w * 0.34f -> {
                                        if (latestState.isSeekable && latestState.durationMs > 0L) {
                                            latestSeekBy(-10_000L, state.mediaToken)
                                            doubleTapAccumSec = if (doubleTapSide == -1 && doubleTapFeedback != null) doubleTapAccumSec + 10 else 10
                                            doubleTapSide = -1
                                            doubleTapFeedback = "−${doubleTapAccumSec}s"
                                            doubleTapSeq++
                                        }
                                    }
                                    offset.x > w * 0.66f -> {
                                        if (latestState.isSeekable && latestState.durationMs > 0L) {
                                            latestSeekBy(10_000L, state.mediaToken)
                                            doubleTapAccumSec = if (doubleTapSide == 1 && doubleTapFeedback != null) doubleTapAccumSec + 10 else 10
                                            doubleTapSide = 1
                                            doubleTapFeedback = "+${doubleTapAccumSec}s"
                                            doubleTapSeq++
                                        }
                                    }
                                    else -> latestTogglePlayPause()
                                }
                            }
                        )
                    }
                    .pointerInput(state.mediaToken) {
                        detectDragGestures(
                            onDragStart = { startOffset ->
                                val w = latestContainerSize.width.toFloat()
                                val h = latestContainerSize.height.toFloat()
                                val edgeTop = 48.dp.toPx()
                                val edgeBottom = 40.dp.toPx()
                                val edgeSide = 24.dp.toPx()
                                ignoreCurrentDrag = latestState.isLocked || isInsideSystemGestureEdge(
                                    x = startOffset.x,
                                    y = startOffset.y,
                                    width = w,
                                    height = h,
                                    topMarginPx = edgeTop,
                                    bottomMarginPx = edgeBottom,
                                    sideMarginPx = edgeSide
                                )
                                seekStartPositionMs = playbackPosition.value
                                seekDeltaMs = 0L
                                pendingGestureX = 0f
                                pendingGestureY = 0f
                                gestureMode = GestureMode.NONE
                            },
                            onDragEnd = {
                                if (!ignoreCurrentDrag && gestureMode == GestureMode.SEEK && seekDeltaMs != 0L &&
                                    latestState.mediaToken == state.mediaToken && latestState.isSeekable
                                ) {
                                    latestSeekTo((seekStartPositionMs + seekDeltaMs).coerceAtLeast(0L), state.mediaToken)
                                }
                                ignoreCurrentDrag = false
                                gestureMode = GestureMode.NONE
                                seekDeltaMs = 0L
                            },
                            onDragCancel = {
                                ignoreCurrentDrag = false
                                gestureMode = GestureMode.NONE
                                seekDeltaMs = 0L
                            },
                            onDrag = { change, dragAmount ->
                                if (ignoreCurrentDrag || latestState.isLocked || latestState.mediaToken != state.mediaToken) return@detectDragGestures
                                change.consume()
                                val w = latestContainerSize.width.coerceAtLeast(1).toFloat()
                                val h = latestContainerSize.height.coerceAtLeast(1).toFloat()
                                val dragSlopPx = 12.dp.toPx()

                                var x = dragAmount.x
                                var y = dragAmount.y
                                if (gestureMode == GestureMode.NONE) {
                                    pendingGestureX += x
                                    pendingGestureY += y
                                    x = pendingGestureX
                                    y = pendingGestureY
                                    if (abs(x) > abs(y) * 1.25f && abs(x) > dragSlopPx) {
                                        if (latestState.isSeekable && latestState.durationMs > 0L) {
                                            gestureMode = GestureMode.SEEK
                                        } else {
                                            ignoreCurrentDrag = true
                                            return@detectDragGestures
                                        }
                                    } else if (abs(y) > dragSlopPx) {
                                        gestureMode = if (change.position.x < w / 2f) {
                                            latestBrightnessGestureStart()
                                            GestureMode.BRIGHTNESS
                                        } else {
                                            latestVolumeGestureStart()
                                            GestureMode.VOLUME
                                        }
                                    }
                                }

                                when (gestureMode) {
                                    GestureMode.BRIGHTNESS -> {
                                        val delta = -y / (h * 0.65f)
                                        brightnessHudValue = latestBrightnessDrag(delta)
                                    }
                                    GestureMode.VOLUME -> {
                                        val delta = -y / (h * 0.65f)
                                        volumeHudValue = latestVolumeDrag(delta)
                                    }
                                    GestureMode.SEEK -> {
                                        val duration = latestState.durationMs.coerceAtLeast(1L)
                                        val sweep = (duration * 0.25).toLong().coerceIn(30_000L, 900_000L)
                                            .coerceAtMost(duration)
                                        val deltaMs = ((x / w) * sweep).toLong()
                                        seekDeltaMs = (seekDeltaMs + deltaMs)
                                            .coerceIn(-seekStartPositionMs, (duration - seekStartPositionMs).coerceAtLeast(0L))
                                    }
                                    GestureMode.NONE -> Unit
                                }
                            }
                        )
                    }
            )
        }

        // 3. Buffering Spinner
        if (state.isBuffering && state.errorMessage == null && !state.isInPipMode && gestureMode == GestureMode.NONE) {
            Row(
                modifier = Modifier.align(Alignment.Center).offset(y = (-62).dp)
                    .clip(RoundedCornerShape(6.dp)).background(XHudScrim).padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CircularProgressIndicator(color = AccentText, strokeWidth = 2.dp, modifier = Modifier.size(15.dp))
                Text(state.bufferingPercent?.let { "Buffering $it%" } ?: "Opening video…",
                    color = Color.White, fontSize = 12.sp)
            }
        }

        // 4. Error Recovery Card (never gets stuck on a black screen!)
        state.errorMessage?.let { errMsg ->
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 28.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(XHudScrim)
                    .border(0.75.dp, XGlassBorder, RoundedCornerShape(10.dp))
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Playback Issue", color = XTextPrimary, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Text(errMsg, color = XTextSecondary, fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = onRetry,
                        colors = ButtonDefaults.buttonColors(containerColor = AccentFill),
                        shape = RoundedCornerShape(5.dp)
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Retry", color = Color.White, fontWeight = FontWeight.SemiBold)
                    }
                    OutlinedButton(
                        onClick = { onToggleHwDecoding(!state.hwDecodingEnabled) },
                        shape = RoundedCornerShape(5.dp)
                    ) {
                        Text(
                            if (state.hwDecodingEnabled) "Try SW Decode" else "Try HW Decode",
                            color = XTextPrimary
                        )
                    }
                    OutlinedButton(onClick = onBack, shape = RoundedCornerShape(5.dp)) {
                        Text("Back", color = XTextSecondary)
                    }
                }
            }
        }

        // 5. Lock Screen Floating Unlock Pill
        if (state.isLocked && state.controlsVisible && !state.isInPipMode) {
            IconButton(
                onClick = onToggleLock,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 22.dp)
                    .size(50.dp)
                    .clip(CircleShape)
                    .background(XGlassPill)
                    .border(0.75.dp, AccentFill.copy(alpha = 0.6f), CircleShape)
            ) {
                Icon(Icons.Default.Lock, contentDescription = "Unlock Screen", tint = AccentText)
            }
        }

        // 6. Modern 2026 Cinema Player HUD
        AnimatedVisibility(
            visible = state.controlsVisible && !state.isLocked && !state.isInPipMode && state.activeSheet == ActiveSheet.NONE && state.errorMessage == null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                // Top Bar
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color(0xCC000000), Color.Transparent)))
                        .pointerInput(Unit) { detectDragGestures { change, _ -> change.consume() } }
                        .padding(horizontal = 14.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    GlassCircleButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White, modifier = Modifier.size(20.dp))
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
                    GlassCircleButton(onClick = { onOpenSheet(ActiveSheet.SUBTITLES) }) {
                        val subActive = state.currentSubtitleTrackId != -1 || state.subtitleTool.activeExternalSrtPath != null
                        Icon(
                            imageVector = Icons.Default.ClosedCaption,
                            contentDescription = "Subtitles",
                            tint = if (subActive) SecondaryAccent else Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    GlassCircleButton(onClick = { onOpenSheet(ActiveSheet.AUDIO_TRACKS) }) {
                        Icon(Icons.Default.Audiotrack, contentDescription = "Audio", tint = Color.White, modifier = Modifier.size(19.dp))
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(XGlassPill)
                            .border(0.75.dp, XGlassBorder, RoundedCornerShape(10.dp))
                            .clickable { onOpenSheet(ActiveSheet.SPEED) }
                            .padding(horizontal = 11.dp, vertical = 8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Speed, contentDescription = null, tint = AccentText, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("${state.playbackSpeed}x", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    GlassCircleButton(onClick = { onOpenSheet(ActiveSheet.MORE_OPTIONS) }) {
                        Icon(Icons.Default.MoreHoriz, contentDescription = "More", tint = Color.White, modifier = Modifier.size(20.dp))
                    }
                }

                // Centered Frosted Cinema Transport Cluster (hidden whenever a drag gesture HUD is active)
                if (shouldShowCenterTransport(state.upNextInSeconds, gestureMode)) {
                    Row(
                        modifier = Modifier.align(Alignment.Center),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(24.dp)
                    ) {
                        if (canSeek) GlassCircleButton(onClick = { onSeekBy(-10_000L, state.mediaToken) }, size = 48.dp) {
                            Icon(Icons.Default.FastRewind, contentDescription = "Rewind 10s", tint = Color.White, modifier = Modifier.size(26.dp))
                        }
                        Box(
                            modifier = Modifier
                                .size(66.dp)
                                .clip(CircleShape)
                                .background(AccentFill)
                                .border(1.dp, Color(0x44FFFFFF), CircleShape)
                                .clickable(onClick = onTogglePlayPause),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (state.isPlaying || state.waitingForAudioFocus || (state.isBuffering && state.isPlayRequested)) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = if (state.isPlaying || state.waitingForAudioFocus || (state.isBuffering && state.isPlayRequested)) "Pause" else "Play",
                                tint = Color.White,
                                modifier = Modifier.size(38.dp)
                            )
                        }
                        if (canSeek) GlassCircleButton(onClick = { onSeekBy(10_000L, state.mediaToken) }, size = 48.dp) {
                            Icon(Icons.Default.FastForward, contentDescription = "Forward 10s", tint = Color.White, modifier = Modifier.size(26.dp))
                        }
                    }
                }

                // Bottom Bar (Scrubber + Utility Dock)
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE0000000))))
                        .pointerInput(Unit) { detectDragGestures { change, _ -> change.consume() } }
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    val positionMs by playbackPosition.collectAsState()
                    val effectivePos = if (isScrubbingSlider) sliderPositionMs.toLong() else positionMs
                    val maxDuration = state.durationMs.coerceAtLeast(1L)

                    DisposableEffect(state.mediaToken) {
                        onDispose {
                            if (isScrubbingSlider) {
                                isScrubbingSlider = false
                                latestOnScrubbingChange(false)
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = Formatters.formatDuration(effectivePos),
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Slider(
                            value = effectivePos.coerceIn(0L, maxDuration).toFloat(),
                            enabled = canSeek,
                            onValueChange = {
                                if (!isScrubbingSlider) {
                                    isScrubbingSlider = true
                                    latestOnScrubbingChange(true)
                                }
                                sliderPositionMs = it
                            },
                            onValueChangeFinished = {
                                if (isScrubbingSlider && latestState.isSeekable && latestState.durationMs > 0L &&
                                    latestState.mediaToken == state.mediaToken
                                ) {
                                    latestSeekTo(sliderPositionMs.toLong(), state.mediaToken)
                                }
                                if (isScrubbingSlider) {
                                    isScrubbingSlider = false
                                    latestOnScrubbingChange(false)
                                }
                            },
                            valueRange = 0f..maxDuration.toFloat(),
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 10.dp),
                            colors = SliderDefaults.colors(
                                thumbColor = AccentText,
                                activeTrackColor = AccentFill,
                                inactiveTrackColor = Color(0x40FFFFFF)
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
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            GlassCircleButton(onClick = onToggleLock, size = 38.dp) {
                                Icon(Icons.Default.LockOpen, contentDescription = "Lock", tint = Color.White, modifier = Modifier.size(18.dp))
                            }
                            GlassCircleButton(onClick = onEnterPip, size = 38.dp) {
                                Icon(Icons.Default.PictureInPictureAlt, contentDescription = "PiP", tint = Color.White, modifier = Modifier.size(18.dp))
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (state.hasPrevious || (canSeek && positionMs > 5_000L)) {
                                GlassCircleButton(onClick = onPrevious, size = 38.dp) {
                                    Icon(Icons.Default.SkipPrevious, contentDescription = "Previous", tint = Color.White, modifier = Modifier.size(20.dp))
                                }
                            }
                            if (state.hasNext) {
                                GlassCircleButton(onClick = onNext, size = 38.dp) {
                                    Icon(Icons.Default.SkipNext, contentDescription = "Next", tint = Color.White, modifier = Modifier.size(20.dp))
                                }
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            GlassCircleButton(onClick = onCycleAspectMode, size = 38.dp) {
                                Icon(Icons.Default.AspectRatio, contentDescription = "Aspect Ratio", tint = Color.White, modifier = Modifier.size(18.dp))
                            }
                            GlassCircleButton(onClick = onToggleOrientation, size = 38.dp) {
                                Icon(Icons.Default.ScreenRotation, contentDescription = "Rotate", tint = Color.White, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }

        // 7. Gesture HUD Overlays (rendered above Cinema Player HUD so controls never obscure seek/brightness/volume feedback)
        if (!state.isInPipMode) {
            if (gestureMode == GestureMode.BRIGHTNESS) {
                CenterHudPill(
                    modifier = Modifier.align(Alignment.Center),
                    icon = { Icon(Icons.Default.BrightnessHigh, contentDescription = null, tint = AccentText) },
                    text = "Brightness ${(brightnessHudValue * 100).toInt()}%",
                    fraction = brightnessHudValue
                )
            } else if (gestureMode == GestureMode.VOLUME) {
                CenterHudPill(
                    modifier = Modifier.align(Alignment.Center),
                    icon = {
                        Icon(
                            Icons.AutoMirrored.Filled.VolumeUp,
                            contentDescription = null,
                            tint = if (volumeHudValue > 100) SecondaryAccent else XTextPrimary
                        )
                    },
                    text = if (volumeHudValue > 100) "Boost ${volumeHudValue}%" else "Volume ${volumeHudValue}%",
                    fraction = (volumeHudValue / 200f).coerceIn(0f, 1f)
                )
            } else if (gestureMode == GestureMode.SEEK) {
                val targetMs = (seekStartPositionMs + seekDeltaMs).coerceIn(0L, state.durationMs.coerceAtLeast(1L))
                val sign = if (seekDeltaMs >= 0) "+" else "−"
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .clip(RoundedCornerShape(8.dp))
                        .background(XGlassPill)
                        .border(0.75.dp, XGlassBorder, RoundedCornerShape(8.dp))
                        .padding(horizontal = 22.dp, vertical = 14.dp)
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
                            color = AccentText,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            if (gestureMode == GestureMode.NONE) {
                doubleTapFeedback?.let { label ->
                    Box(
                        modifier = Modifier
                            .align(if (label.startsWith("−")) Alignment.CenterStart else Alignment.CenterEnd)
                            .padding(horizontal = 44.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(XGlassPill)
                            .border(0.75.dp, XGlassBorder, RoundedCornerShape(10.dp))
                            .padding(horizontal = 18.dp, vertical = 10.dp)
                    ) {
                        Text(label, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }

            // Top-center Sleep Notice + Toast stacked so they never overlap
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 62.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (!state.isLocked && state.activeSheet == ActiveSheet.NONE) {
                    SleepNotice(sleepRemaining, state.sleepAtEpisodeEnd, state.controlsVisible, Modifier)
                }
                state.toastMessage?.let { msg ->
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(XGlassPill)
                            .border(0.75.dp, XGlassBorder, RoundedCornerShape(10.dp))
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        Text(msg, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }

        // 8. Bottom Sheets
        if (state.activeSheet != ActiveSheet.NONE && !state.isInPipMode) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0x99000000))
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
                    ) { }
                ) {
                    when (state.activeSheet) {
                        ActiveSheet.SUBTITLES -> SubtitleSearchAndSyncSheet(
                            state = state,
                            currentPlaybackPosition = { playbackPosition.value },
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
                            sleepRemaining = sleepRemaining,
                            onToggleBackgroundAudio = onToggleBackgroundAudio,
                            onToggleHwDecoding = onToggleHwDecoding,
                            onResetBrightness = onResetBrightness,
                            onSeekChapter = { onSeekTo(it, state.mediaToken); onOpenSheet(ActiveSheet.NONE) },
                            onClose = { onOpenSheet(ActiveSheet.NONE) }
                        )
                        ActiveSheet.NONE -> Unit
                    }
                }
            }
        }
        if (!state.isInPipMode) state.upNextInSeconds?.let { seconds ->
            val compact = shouldUseCompactUpNext(state.isLocked, state.activeSheet, gestureMode)
            Row(
                modifier = Modifier.align(if (compact) Alignment.TopCenter else Alignment.Center)
                    .zIndex(10f).padding(12.dp).clip(RoundedCornerShape(10.dp))
                    .background(XHudScrim).padding(horizontal = 12.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Up next in ${seconds}s", fontWeight = FontWeight.SemiBold, color = Color.White)
                OutlinedButton(onClick = onCancelUpNext) { Text("Cancel") }
                if (!compact) Button(onClick = onNext) { Text("Play next") }
            }
        }
    }
}

@Composable
private fun SleepNotice(remaining: StateFlow<Int?>, atEnd: Boolean, controlsVisible: Boolean, modifier: Modifier) {
    val seconds by remaining.collectAsState()
    if (!controlsVisible && (seconds ?: Int.MAX_VALUE) > 15) return
    val label = seconds?.let { "Sleep: ${it / 60}m ${it % 60}s" }
        ?: if (atEnd) "Sleep: end of video" else return
    Text(label, color = Color.White, fontSize = 12.sp,
        modifier = modifier.clip(RoundedCornerShape(5.dp)).background(XHudScrim).padding(6.dp))
}

@Composable
private fun GlassCircleButton(
    onClick: () -> Unit,
    size: androidx.compose.ui.unit.Dp = 40.dp,
    content: @Composable () -> Unit
) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(XGlassPill)
            .border(0.75.dp, XGlassBorder, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        content()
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
            .clip(RoundedCornerShape(8.dp))
            .background(XGlassPill)
            .border(0.75.dp, XGlassBorder, RoundedCornerShape(8.dp))
            .padding(horizontal = 22.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        icon()
        Text(text, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        Box(
            modifier = Modifier
                .width(124.dp)
                .height(4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(Color(0x44FFFFFF))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction.coerceIn(0f, 1f))
                    .height(4.dp)
                    .background(AccentFill)
            )
        }
    }
}
