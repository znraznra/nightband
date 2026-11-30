package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.example.MainActivity
import com.example.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class RadioPlayerService : MediaSessionService() {

    private var exoPlayer: ExoPlayer? = null
    private var mediaSession: MediaSession? = null
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var wasPlayingBeforeNetworkLoss = false
    private var activeUrl: String? = null
    private var fallbackUrl: String? = null
    private var activeStationName: String = "Nightband Radio"
    private var activeCountry: String = "Live Stream"
    private var triedFallback = false

    companion object {
        const val NOTIFICATION_ID = 1001
        const val CHANNEL_ID = "nightband_playback_channel"
        const val ACTION_PLAY = "com.example.action.PLAY"
        const val ACTION_PAUSE = "com.example.action.PAUSE"
        const val ACTION_RESUME = "com.example.action.RESUME"
        const val ACTION_STOP = "com.example.action.STOP"
        const val EXTRA_STREAM_URL = "extra_stream_url"
        const val EXTRA_FALLBACK_URL = "extra_fallback_url"
        const val EXTRA_STATION_NAME = "extra_station_name"
        const val EXTRA_STATION_COUNTRY = "extra_station_country"

        fun playStream(
            context: Context,
            url: String,
            fallbackUrl: String,
            name: String,
            country: String
        ) {
            val intent = Intent(context, RadioPlayerService::class.java).apply {
                action = ACTION_PLAY
                putExtra(EXTRA_STREAM_URL, url)
                putExtra(EXTRA_FALLBACK_URL, fallbackUrl)
                putExtra(EXTRA_STATION_NAME, name)
                putExtra(EXTRA_STATION_COUNTRY, country)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun togglePauseResume(context: Context, isCurrentlyPlaying: Boolean) {
            val intent = Intent(context, RadioPlayerService::class.java).apply {
                action = if (isCurrentlyPlaying) ACTION_PAUSE else ACTION_RESUME
            }
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (e: Exception) {
                Log.w("RadioPlayerService", "Failed to toggle playback", e)
            }
        }

        fun stopPlayback(context: Context) {
            try {
                context.stopService(Intent(context, RadioPlayerService::class.java))
            } catch (e: Exception) {
                Log.w("RadioPlayerService", "Failed to stop service", e)
            }
            PlaybackStateHolder.updatePlaying(false)
            PlaybackStateHolder.updateBuffering(false)
        }
    }

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()

        val notificationProvider = DefaultMediaNotificationProvider.Builder(this)
            .setChannelId(CHANNEL_ID)
            .setChannelName(R.string.notification_channel_name)
            .setNotificationId(NOTIFICATION_ID)
            .build()
        notificationProvider.setSmallIcon(android.R.drawable.ic_media_play)
        setMediaNotificationProvider(notificationProvider)

        val bandwidthMeter = DefaultBandwidthMeter.Builder(this).build()
        // minBufferMs (6000) >= bufferForPlaybackAfterRebufferMs (3000) >= bufferForPlaybackMs (1500)
        // Capped at 2MB target buffer bytes to strictly respect 128MB RAM devices
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(6_000, 15_000, 1_500, 3_000)
            .setTargetBufferBytes(2 * 1024 * 1024)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()

        val player = ExoPlayer.Builder(this)
            .setBandwidthMeter(bandwidthMeter)
            .setLoadControl(loadControl)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .setUsage(C.USAGE_MEDIA)
                    .build(),
                true
            )
            .setHandleAudioBecomingNoisy(true)
            .build()

        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                PlaybackStateHolder.updatePlaying(isPlaying)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_BUFFERING -> PlaybackStateHolder.updateBuffering(true)
                    Player.STATE_READY -> PlaybackStateHolder.updateBuffering(false)
                    Player.STATE_ENDED -> {
                        PlaybackStateHolder.updateBuffering(false)
                        PlaybackStateHolder.updatePlaying(false)
                    }
                    Player.STATE_IDLE -> PlaybackStateHolder.updateBuffering(false)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val fb = fallbackUrl
                if (!triedFallback && !fb.isNullOrBlank() && fb != activeUrl) {
                    triedFallback = true
                    Log.w("RadioPlayerService", "Primary stream failed, retrying fallback URL")
                    startExoPlayback(fb, activeStationName, activeCountry)
                } else {
                    Log.e("RadioPlayerService", "Playback error: ${error.errorCodeName}", error)
                    PlaybackStateHolder.updateError("Stream unavailable (${error.errorCodeName})")
                }
            }
        })

        exoPlayer = player

        val sessionPendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        mediaSession = MediaSession.Builder(this, player)
            .setSessionActivity(sessionPendingIntent)
            .build()

        // Hook SleepTimerManager volume fade-outs directly into ExoPlayer volume
        serviceScope.launch {
            PlaybackStateHolder.playbackState
                .map { it.volume }
                .distinctUntilChanged()
                .collect { vol ->
                    exoPlayer?.volume = vol
                }
        }

        registerNetworkCallback()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        return mediaSession
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val result = super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_PLAY -> {
                val url = intent.getStringExtra(EXTRA_STREAM_URL)
                val fbUrl = intent.getStringExtra(EXTRA_FALLBACK_URL)
                val name = intent.getStringExtra(EXTRA_STATION_NAME) ?: "Nightband Radio"
                val country = intent.getStringExtra(EXTRA_STATION_COUNTRY) ?: "Live Stream"
                if (!url.isNullOrBlank()) {
                    activeUrl = url
                    fallbackUrl = fbUrl
                    activeStationName = name
                    activeCountry = country
                    triedFallback = false
                    ensureForegroundStarted(name)
                    startExoPlayback(url, name, country)
                } else {
                    ensureForegroundStarted(activeStationName)
                }
            }
            ACTION_PAUSE -> {
                exoPlayer?.pause()
            }
            ACTION_RESUME -> {
                val current = exoPlayer
                if (current != null) {
                    if (current.mediaItemCount == 0 && !activeUrl.isNullOrBlank()) {
                        ensureForegroundStarted(activeStationName)
                        startExoPlayback(activeUrl!!, activeStationName, activeCountry)
                    } else {
                        ensureForegroundStarted(activeStationName)
                        current.play()
                    }
                }
            }
            ACTION_STOP -> {
                exoPlayer?.stop()
                PlaybackStateHolder.updatePlaying(false)
                PlaybackStateHolder.updateBuffering(false)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return result
    }

    private fun ensureForegroundStarted(stationName: String) {
        try {
            startForeground(NOTIFICATION_ID, createFallbackNotification(stationName))
        } catch (e: Exception) {
            Log.w("RadioPlayerService", "Unable to start foreground immediately", e)
        }
    }

    private fun startExoPlayback(url: String, name: String, country: String) {
        PlaybackStateHolder.updateError(null)
        PlaybackStateHolder.updateBuffering(true)
        val metadata = MediaMetadata.Builder()
            .setTitle(name)
            .setArtist(country)
            .setStation(name)
            .build()
        val mediaItem = MediaItem.Builder()
            .setUri(url)
            .setMediaMetadata(metadata)
            .build()

        exoPlayer?.apply {
            stop()
            clearMediaItems()
            setMediaItem(mediaItem)
            volume = PlaybackStateHolder.playbackState.value.volume
            prepare()
            playWhenReady = true
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = getString(R.string.notification_channel_description)
                setSound(null, null)
                enableVibration(false)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    private fun createFallbackNotification(stationName: String): Notification {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(stationName)
            .setContentText("Connecting stream…")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(pendingIntent)
            .setSilent(true)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
    }

    private fun registerNetworkCallback() {
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            connectivityManager = cm
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onLost(network: Network) {
                    mainHandler.post {
                        exoPlayer?.let { player ->
                            if (player.isPlaying || player.playWhenReady) {
                                wasPlayingBeforeNetworkLoss = true
                                player.pause()
                                PlaybackStateHolder.updateError("Network lost — waiting to resume")
                            }
                        }
                    }
                }

                override fun onAvailable(network: Network) {
                    mainHandler.post {
                        if (wasPlayingBeforeNetworkLoss) {
                            wasPlayingBeforeNetworkLoss = false
                            PlaybackStateHolder.updateError(null)
                            exoPlayer?.let { player ->
                                if (player.playbackState == Player.STATE_IDLE && !activeUrl.isNullOrBlank()) {
                                    player.prepare()
                                }
                                player.play()
                            }
                        }
                    }
                }
            }
            networkCallback = callback
            cm.registerDefaultNetworkCallback(callback)
        } catch (e: Exception) {
            Log.w("RadioPlayerService", "NetworkCallback registration failed", e)
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        serviceScope.cancel()
        networkCallback?.let { callback ->
            try {
                connectivityManager?.unregisterNetworkCallback(callback)
            } catch (_: Exception) {
            }
        }
        mediaSession?.run {
            player.release()
            release()
            mediaSession = null
        }
        exoPlayer = null
        PlaybackStateHolder.updatePlaying(false)
        PlaybackStateHolder.updateBuffering(false)
        super.onDestroy()
    }
}
