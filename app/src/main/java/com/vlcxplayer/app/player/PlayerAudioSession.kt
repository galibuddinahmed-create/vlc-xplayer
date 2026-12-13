package com.vlcxplayer.app.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat

/** Owns Android audio priority and public transport controls for one player window. */
internal class PlayerAudioSession(
    private val context: Context,
    private val audio: AudioManager,
    private val onInterruption: (resumeWhenFocusReturns: Boolean) -> Unit,
    private val onFocusReturned: () -> Unit,
    private val onNoisy: () -> Unit,
    controls: MediaSession.Callback
) {
    private val main = Handler(Looper.getMainLooper())
    private var requested = false
    private var held = false
    private var closed = false
    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
        .setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener({ change ->
            if (!closed && requested) when (change) {
                AudioManager.AUDIOFOCUS_GAIN -> { held = true; onFocusReturned() }
                AudioManager.AUDIOFOCUS_LOSS -> { abandon(); onInterruption(false) }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                    held = false
                    onInterruption(true)
                }
            }
        }, main).build()
    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!closed && intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) onNoisy()
        }
    }
    private val session = MediaSession(context, "VeloPlayback").apply { setCallback(controls, main) }
    private var metadataTitle: String? = null
    private var metadataDuration = -1L
    private var active = false
    private var lastState = -1
    private var lastActions = 0L
    private var lastRate = -1f
    private var lastUpdate = 0L
    private val noisyRegistered = runCatching {
        ContextCompat.registerReceiver(context, noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED)
    }.isSuccess

    fun request(): Boolean {
        if (closed) return false
        if (held) return true
        if (requested) return false // Wait for Android to return a temporarily lost focus grant.
        val granted = audio.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        requested = granted
        held = granted
        return granted
    }

    fun abandon() {
        val shouldAbandon = requested
        requested = false
        held = false
        if (shouldAbandon) audio.abandonAudioFocusRequest(focusRequest)
    }

    fun update(state: PlayerUiState, visible: Boolean) {
        if (closed) return
        if (state.isVaultSession || state.uriString.isBlank() || !visible) {
            if (active) {
                session.isActive = false
                active = false
            }
            if (metadataTitle != null) {
                metadataTitle = null
                metadataDuration = -1L
                session.setMetadata(null)
            }
            return
        }
        if (metadataTitle != state.title || metadataDuration != state.durationMs) {
            metadataTitle = state.title
            metadataDuration = state.durationMs
            session.setMetadata(MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, state.title)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, state.durationMs)
                .build())
        }
        var actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP
        if (state.isSeekable && state.durationMs > 0L) actions = actions or PlaybackState.ACTION_SEEK_TO
        if (state.hasPrevious || state.isSeekable) actions = actions or PlaybackState.ACTION_SKIP_TO_PREVIOUS
        if (state.hasNext) actions = actions or PlaybackState.ACTION_SKIP_TO_NEXT
        val playbackState = when {
            state.errorMessage != null -> PlaybackState.STATE_ERROR
            state.isBuffering -> PlaybackState.STATE_BUFFERING
            state.isPlaying -> PlaybackState.STATE_PLAYING
            else -> PlaybackState.STATE_PAUSED
        }
        val rate = if (state.isPlaying && !state.isBuffering) state.playbackSpeed else 0f
        val now = SystemClock.elapsedRealtime()
        if (!active || lastState != playbackState || lastActions != actions || lastRate != rate || now - lastUpdate >= 1_000L) {
            session.setPlaybackState(PlaybackState.Builder().setActions(actions)
                .setState(playbackState, state.positionMs, rate).build())
            lastState = playbackState
            lastActions = actions
            lastRate = rate
            lastUpdate = now
        }
        if (!active) {
            session.isActive = true
            active = true
        }
    }

    fun close() {
        if (closed) return
        closed = true
        abandon()
        if (noisyRegistered) context.unregisterReceiver(noisy)
        session.release()
    }
}
