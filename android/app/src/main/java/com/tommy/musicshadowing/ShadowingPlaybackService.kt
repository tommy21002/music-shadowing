package com.tommy.musicshadowing

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.media.app.NotificationCompat.MediaStyle
import androidx.media.session.MediaButtonReceiver

class ShadowingPlaybackService : Service() {

    companion object {
        const val CHANNEL_ID = "music_shadowing_playback"
        const val NOTIF_ID = 1001

        const val ACTION_START_OR_UPDATE = "com.tommy.musicshadowing.START_OR_UPDATE"
        const val ACTION_STOP_SERVICE = "com.tommy.musicshadowing.STOP_SERVICE"
        const val ACTION_CMD_PREV = "com.tommy.musicshadowing.CMD_PREV"
        const val ACTION_CMD_TOGGLE = "com.tommy.musicshadowing.CMD_TOGGLE"
        const val ACTION_CMD_NEXT = "com.tommy.musicshadowing.CMD_NEXT"

        const val EXTRA_PLAYING = "playing"
        const val EXTRA_TITLE = "title"
        const val EXTRA_ARTIST = "artist"
        const val EXTRA_ALBUM = "album"

        @Volatile
        var onMediaAction: ((String) -> Unit)? = null
    }

    private lateinit var mediaSession: MediaSessionCompat
    private var wakeLock: PowerManager.WakeLock? = null
    private var isPlayingNow: Boolean = false
    private var curTitle: String = "耳だけ音楽シャドーイング"
    private var curArtist: String = ""
    private var curAlbum: String = "耳だけ音楽シャドーイング"

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        initMediaSession()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                CHANNEL_ID,
                "シャドーイング再生",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "ロック画面・Pixel Watchからの再生操作を維持します"
                setShowBadge(false)
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun initMediaSession() {
        mediaSession = MediaSessionCompat(this, "MusicShadowingSession").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() {
                    onMediaAction?.invoke("play")
                }

                override fun onPause() {
                    onMediaAction?.invoke("pause")
                }

                override fun onStop() {
                    onMediaAction?.invoke("stop")
                }

                override fun onSkipToNext() {
                    onMediaAction?.invoke("next")
                }

                override fun onSkipToPrevious() {
                    onMediaAction?.invoke("prev")
                }
            })
            isActive = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent != null) {
            MediaButtonReceiver.handleIntent(mediaSession, intent)
            when (intent.action) {
                ACTION_CMD_PREV -> {
                    onMediaAction?.invoke("prev")
                    return START_STICKY
                }
                ACTION_CMD_TOGGLE -> {
                    onMediaAction?.invoke(if (isPlayingNow) "pause" else "play")
                    return START_STICKY
                }
                ACTION_CMD_NEXT -> {
                    onMediaAction?.invoke("next")
                    return START_STICKY
                }
                ACTION_STOP_SERVICE -> {
                    isPlayingNow = false
                    updateSessionState()
                    releaseWakeLock()
                    ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return START_NOT_STICKY
                }
                ACTION_START_OR_UPDATE -> {
                    isPlayingNow = intent.getBooleanExtra(EXTRA_PLAYING, isPlayingNow)
                    val t = intent.getStringExtra(EXTRA_TITLE)
                    val a = intent.getStringExtra(EXTRA_ARTIST)
                    val al = intent.getStringExtra(EXTRA_ALBUM)
                    if (!t.isNullOrBlank()) curTitle = t
                    if (a != null) curArtist = a
                    if (!al.isNullOrBlank()) curAlbum = al
                }
            }
        }

        if (isPlayingNow) {
            acquireWakeLock()
        } else {
            releaseWakeLock()
        }
        updateSessionState()
        val notif = buildNotification()
        ServiceCompat.startForeground(
            this,
            NOTIF_ID,
            notif,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            } else {
                0
            }
        )
        return START_STICKY
    }

    private fun updateSessionState() {
        val actions = PlaybackStateCompat.ACTION_PLAY or
            PlaybackStateCompat.ACTION_PAUSE or
            PlaybackStateCompat.ACTION_PLAY_PAUSE or
            PlaybackStateCompat.ACTION_STOP or
            PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
            PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS

        val stateCode = if (isPlayingNow) {
            PlaybackStateCompat.STATE_PLAYING
        } else {
            PlaybackStateCompat.STATE_PAUSED
        }

        val state = PlaybackStateCompat.Builder()
            .setActions(actions)
            .setState(stateCode, PlaybackStateCompat.PLAYBACK_POSITION_UNKNOWN, if (isPlayingNow) 1.0f else 0f)
            .build()
        mediaSession.setPlaybackState(state)

        val meta = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, curTitle)
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, curArtist)
            .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, curAlbum)
            .build()
        mediaSession.setMetadata(meta)
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPi = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val prevPi = serviceActionPendingIntent(ACTION_CMD_PREV, 101)
        val togglePi = serviceActionPendingIntent(ACTION_CMD_TOGGLE, 102)
        val nextPi = serviceActionPendingIntent(ACTION_CMD_NEXT, 103)

        val toggleIcon = if (isPlayingNow) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        val toggleLabel = if (isPlayingNow) "停止" else "再生"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_music)
            .setContentTitle(curTitle)
            .setContentText(if (curArtist.isNotBlank()) curArtist else curAlbum)
            .setSubText(curAlbum)
            .setContentIntent(contentPi)
            .setOngoing(isPlayingNow)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(android.R.drawable.ic_media_previous, "前へ", prevPi)
            .addAction(toggleIcon, toggleLabel, togglePi)
            .addAction(android.R.drawable.ic_media_next, "次へ", nextPi)
            .setStyle(
                MediaStyle()
                    .setMediaSession(mediaSession.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )
            .build()
    }

    private fun serviceActionPendingIntent(action: String, reqCode: Int): PendingIntent {
        val intent = Intent(this, ShadowingPlaybackService::class.java).apply {
            this.action = action
        }
        return PendingIntent.getService(
            this, reqCode, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MusicShadowing::Playback").apply {
                acquire(2 * 60 * 60 * 1000L) // 安全のため最大2時間
            }
        } catch (_: Exception) {}
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (_: Exception) {}
        wakeLock = null
    }

    override fun onDestroy() {
        releaseWakeLock()
        try {
            mediaSession.isActive = false
            mediaSession.release()
        } catch (_: Exception) {}
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
