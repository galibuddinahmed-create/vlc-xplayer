package com.vlcxplayer.app.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.session.MediaSession
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import java.lang.ref.WeakReference

/** Keeps an explicitly enabled, public playback window runnable when its screen turns off. */
class PublicPlaybackService : Service() {
    private var key: String? = null
    private val playbackWakeLock by lazy {
        getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:PublicAudio").apply { setReferenceCounted(false) }
    }

    private fun keepCpu(playing: Boolean) {
        if (playing && !playbackWakeLock.isHeld) playbackWakeLock.acquire()
        else if (!playing && playbackWakeLock.isHeld) playbackWakeLock.release()
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(NOTIFICATION, notification)
    }

    private fun stopSelfAfterForeground(startId: Int) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Background playback", NotificationManager.IMPORTANCE_LOW))
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Velo background audio")
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .build()
        startForegroundCompat(notification)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    @Suppress("DEPRECATION")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val incoming = intent?.getStringExtra(EXTRA_KEY)
        val token = intent?.getParcelableExtra<MediaSession.Token>(EXTRA_TOKEN)
        val stop = intent?.getParcelableExtra<PendingIntent>(EXTRA_STOP)
        if (incoming == null || incoming != expectedKey || pendingStop || token == null || stop == null) {
            if (activeKey == null || activeKey != expectedKey) {
                stopSelfAfterForeground(startId)
            } else {
                stopSelf(startId)
            }
            return START_NOT_STICKY
        }
        key = incoming
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Background playback", NotificationManager.IMPORTANCE_LOW))
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Velo background audio")
            .setContentText("Public video playback")
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOngoing(true)
            .setStyle(Notification.MediaStyle().setMediaSession(token).setShowActionsInCompactView(0))
            .addAction(Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stop).build())
            .build()
        startForegroundCompat(notification)
        active = WeakReference(this)
        activeKey = incoming
        keepCpu(initialPlaying)
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        keepCpu(false)
        if (activeKey == key) {
            activeKey = null
            active = null
        }
        if (expectedKey == null) pendingStop = false
        key?.let {
            sendBroadcast(Intent(PlayerAudioSession.ACTION_TRANSPORT).setPackage(packageName)
                .putExtra(EXTRA_KEY, it).putExtra(PlayerAudioSession.EXTRA_COMMAND, PlayerAudioSession.BACKGROUND_ENDED))
        }
        super.onDestroy()
    }

    companion object {
        internal const val EXTRA_KEY = "key"
        internal const val EXTRA_TOKEN = "session"
        internal const val EXTRA_STOP = "stop"
        private const val CHANNEL = "velo_public_playback"
        private const val NOTIFICATION = 3115
        @Volatile internal var activeKey: String? = null
            private set
        @Volatile internal var expectedKey: String? = null
        @Volatile internal var pendingStop: Boolean = false
        private var active: WeakReference<PublicPlaybackService>? = null
        private var initialPlaying = false

        internal fun updatePlaying(key: String, playing: Boolean) {
            if (expectedKey != key) return
            initialPlaying = playing
            if (activeKey == key) active?.get()?.keepCpu(playing)
        }
    }
}
