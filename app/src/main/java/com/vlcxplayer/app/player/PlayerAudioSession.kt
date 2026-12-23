package com.vlcxplayer.app.player

import android.app.PendingIntent
import android.app.RemoteAction
import android.graphics.drawable.Icon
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
import java.util.UUID
import androidx.core.content.ContextCompat

/** Owns Android audio priority and public transport controls for one player window. */
internal class PlayerAudioSession(
    private val context: Context,
    private val audio: AudioManager,
    private val onInterruption: (resumeWhenFocusReturns: Boolean) -> Unit,
    private val onFocusReturned: () -> Unit,
    private val onNoisy: () -> Unit,
    private val onTransportCommand: (String) -> Unit,
    controls: MediaSession.Callback
) {
    private val main = Handler(Looper.getMainLooper())
    private var requested = false
    private var held = false
    private var closed = false
    private var backgroundRequested = false
    private val transportKey = UUID.randomUUID().toString()
    private val transportActions = mutableMapOf<String, PendingIntent>()
    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
        .setWillPauseWhenDucked(true)
        .setAcceptsDelayedFocusGain(true)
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

    private val transport = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!closed && intent.getStringExtra(PublicPlaybackService.EXTRA_KEY) == transportKey) {
                val command = intent.getStringExtra(EXTRA_COMMAND) ?: return
                if (command == BACKGROUND_ENDED) backgroundRequested = false
                onTransportCommand(command)
            }
        }
    }
    private val transportRegistered = runCatching {
        ContextCompat.registerReceiver(context, transport, IntentFilter(ACTION_TRANSPORT), ContextCompat.RECEIVER_NOT_EXPORTED)
    }.isSuccess

    enum class Focus { GRANTED, WAITING, DENIED }

    fun request(): Focus {
        if (closed) return Focus.DENIED
        if (held) return Focus.GRANTED
        if (requested) return Focus.WAITING
        val result = runCatching { audio.requestAudioFocus(focusRequest) }.getOrNull()
        held = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        requested = held || result == AudioManager.AUDIOFOCUS_REQUEST_DELAYED
        return when {
            held -> Focus.GRANTED
            requested -> Focus.WAITING
            else -> Focus.DENIED
        }
    }

    private fun pending(command: String): PendingIntent = transportActions.getOrPut(command) {
        PendingIntent.getBroadcast(context, command.hashCode(), Intent(ACTION_TRANSPORT).setPackage(context.packageName)
            .setData(android.net.Uri.parse("velo-transport://action/$transportKey/$command"))
            .putExtra(PublicPlaybackService.EXTRA_KEY, transportKey).putExtra(EXTRA_COMMAND, command),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT)
    }

    fun pipActions(state: PlayerUiState): List<RemoteAction> {
        if (!transportRegistered || state.uriString.isBlank()) return emptyList()
        val mayPause = state.isPlaying || state.waitingForAudioFocus || (state.isBuffering && state.isPlayRequested)
        fun action(res: Int, label: String, command: String) =
            RemoteAction(Icon.createWithResource(context, res), label, label, pending(command))
        return buildList {
            if (state.hasPrevious || state.isSeekable) add(action(android.R.drawable.ic_media_previous, "Previous or restart", PREVIOUS))
            add(if (mayPause) action(android.R.drawable.ic_media_pause, "Pause", PAUSE)
                else action(android.R.drawable.ic_media_play, "Play", PLAY))
            if (state.hasNext) add(action(android.R.drawable.ic_media_next, "Next", NEXT))
        }
    }

    fun startBackground(): Boolean {
        if (closed || !transportRegistered) return false
        if (backgroundRequested) return true
        PublicPlaybackService.expectedKey = transportKey
        PublicPlaybackService.pendingStop = false
        PublicPlaybackService.updatePlaying(transportKey, lastState == PlaybackState.STATE_PLAYING)
        val started = runCatching {
            ContextCompat.startForegroundService(context, Intent(context, PublicPlaybackService::class.java)
                .putExtra(PublicPlaybackService.EXTRA_KEY, transportKey)
                .putExtra(PublicPlaybackService.EXTRA_TOKEN, session.sessionToken)
                .putExtra(PublicPlaybackService.EXTRA_STOP, pending(STOP_BACKGROUND)))
        }.isSuccess
        backgroundRequested = started
        if (!started && PublicPlaybackService.expectedKey == transportKey) PublicPlaybackService.expectedKey = null
        return started
    }

    fun hasBackground(): Boolean = backgroundRequested && PublicPlaybackService.activeKey == transportKey

    fun stopBackground() {
        if (!backgroundRequested) return
        backgroundRequested = false
        val ownsExpected = PublicPlaybackService.expectedKey == transportKey
        val ownsActive = PublicPlaybackService.activeKey == transportKey
        PublicPlaybackService.updatePlaying(transportKey, false)
        if (ownsExpected) {
            PublicPlaybackService.expectedKey = null
            PublicPlaybackService.pendingStop = true
        }
        if (ownsExpected || ownsActive) {
            context.stopService(Intent(context, PublicPlaybackService::class.java))
        }
    }

    fun abandon() {
        val shouldAbandon = requested
        requested = false
        held = false
        if (shouldAbandon) audio.abandonAudioFocusRequest(focusRequest)
    }

    fun update(state: PlayerUiState, visible: Boolean, positionMs: Long) {
        if (closed) return
        PublicPlaybackService.updatePlaying(transportKey, visible && state.isPlaying)
        if (state.uriString.isBlank() || !visible) {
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
                .setState(playbackState, positionMs, rate).build())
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
        stopBackground()
        if (noisyRegistered) context.unregisterReceiver(noisy)
        if (transportRegistered) context.unregisterReceiver(transport)
        transportActions.values.forEach { it.cancel() }
        session.release()
    }

    companion object {
        const val ACTION_TRANSPORT = "com.vlcxplayer.app.PLAYER_TRANSPORT"
        const val EXTRA_COMMAND = "command"
        const val PLAY = "play"
        const val PAUSE = "pause"
        const val NEXT = "next"
        const val PREVIOUS = "previous"
        const val STOP_BACKGROUND = "stop-background"
        const val BACKGROUND_ENDED = "background-ended"
    }
}
