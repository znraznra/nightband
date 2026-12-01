package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.example.MainActivity
import com.example.R
import com.example.data.db.StationEntity
import com.example.widget.NightbandWidgetProvider
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class RadioPlayerService : MediaSessionService() {

    private lateinit var sharedPlayer: ExoPlayer
    private var mediaSession: MediaSession? = null
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var batteryReceiver: BroadcastReceiver? = null
    private var widgetTickerJob: Job? = null
    private var reconnectRunnable: Runnable? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var wasPlayingBeforeNetworkLoss = false
    private var activeUrl: String? = null
    private var fallbackUrl: String? = null
    private var activeStationName: String = "Nightband Radio"
    private var activeCountry: String = "Live Stream"
    private var triedFallback = false
    private var reconnectAttempts = 0

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            PlaybackStateHolder.updatePlaying(isPlaying)
            if (isPlaying) {
                reconnectAttempts = 0
                startWidgetTicker()
            } else {
                stopWidgetTicker()
            }
            NightbandWidgetProvider.updateAllWidgets(this@RadioPlayerService)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_BUFFERING -> PlaybackStateHolder.updateBuffering(true)
                Player.STATE_READY -> {
                    PlaybackStateHolder.updateBuffering(false)
                    reconnectAttempts = 0
                }
                Player.STATE_ENDED -> {
                    PlaybackStateHolder.updateBuffering(false)
                    PlaybackStateHolder.updatePlaying(false)
                    // Live radio streams should silently reconnect if an upstream chunk stream ends unexpectedly
                    if (PlaybackPersistence.wasPlaying(this@RadioPlayerService)) {
                        scheduleReconnect()
                    }
                }
                Player.STATE_IDLE -> PlaybackStateHolder.updateBuffering(false)
            }
            NightbandWidgetProvider.updateAllWidgets(this@RadioPlayerService)
        }

        override fun onPlayerError(error: PlaybackException) {
            val fb = fallbackUrl
            if (!triedFallback && !fb.isNullOrBlank() && fb != activeUrl) {
                triedFallback = true
                Log.w("RadioPlayerService", "Primary stream failed, retrying fallback URL")
                startExoPlayback(fb, activeStationName, activeCountry)
            } else if (reconnectAttempts < MAX_RECONNECT_ATTEMPTS &&
                PlaybackPersistence.wasPlaying(this@RadioPlayerService)
            ) {
                scheduleReconnect()
            } else {
                Log.e("RadioPlayerService", "Playback error: ${error.errorCodeName}", error)
                PlaybackStateHolder.updateError("Stream unavailable (${error.errorCodeName})")
                NightbandWidgetProvider.updateAllWidgets(this@RadioPlayerService)
            }
        }
    }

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
        private const val MAX_RECONNECT_ATTEMPTS = 3

        fun playStream(
            context: Context,
            url: String,
            fallbackUrl: String,
            name: String,
            country: String
        ) {
            PlaybackPersistence.savePlayingIntent(context, true)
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
            PlaybackPersistence.savePlayingIntent(context, !isCurrentlyPlaying)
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
            PlaybackPersistence.savePlayingIntent(context, false)
            try {
                context.stopService(Intent(context, RadioPlayerService::class.java))
            } catch (e: Exception) {
                Log.w("RadioPlayerService", "Failed to stop service", e)
            }
            PlaybackStateHolder.updatePlaying(false)
            PlaybackStateHolder.updateBuffering(false)
            NightbandWidgetProvider.updateAllWidgets(context)
        }
    }

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()

        // Configure Media3's native notification & lock-screen media player widget
        val notificationProvider = DefaultMediaNotificationProvider.Builder(this)
            .setChannelId(CHANNEL_ID)
            .setChannelName(R.string.notification_channel_name)
            .setNotificationId(NOTIFICATION_ID)
            .build()
        notificationProvider.setSmallIcon(android.R.drawable.ic_media_play)
        setMediaNotificationProvider(notificationProvider)

        // Single shared ExoPlayer instance across the process
        sharedPlayer = SharedPlayerManager.getOrCreatePlayer(this)
        sharedPlayer.removeListener(playerListener)
        sharedPlayer.addListener(playerListener)

        val sessionPendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        mediaSession = MediaSession.Builder(this, sharedPlayer)
            .setSessionActivity(sessionPendingIntent)
            .setCallback(object : MediaSession.Callback {
                override fun onConnect(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo
                ): MediaSession.ConnectionResult {
                    if (session.isMediaNotificationController(controller)) {
                        val playerCommands = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS
                            .buildUpon()
                            .remove(Player.COMMAND_SEEK_TO_PREVIOUS)
                            .remove(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                            .remove(Player.COMMAND_SEEK_TO_NEXT)
                            .remove(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                            .build()
                        return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                            .setAvailablePlayerCommands(playerCommands)
                            .build()
                    }
                    return MediaSession.ConnectionResult.AcceptedResultBuilder(session).build()
                }

                override fun onPlaybackResumption(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo
                ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                    val last = PlaybackPersistence.loadLastStation(this@RadioPlayerService)
                    return if (last != null) {
                        PlaybackStateHolder.updateStation(last)
                        val item = buildMediaItem(
                            url = last.urlResolved.ifBlank { last.url },
                            name = last.name,
                            country = last.country
                        )
                        Futures.immediateFuture(
                            MediaSession.MediaItemsWithStartPosition(
                                listOf(item),
                                0,
                                0L
                            )
                        )
                    } else {
                        super.onPlaybackResumption(mediaSession, controller)
                    }
                }
            })
            .build()

        // Hook SleepTimerManager volume fade-outs into the single shared ExoPlayer
        serviceScope.launch {
            PlaybackStateHolder.playbackState
                .map { it.volume }
                .distinctUntilChanged()
                .collect { vol ->
                    sharedPlayer.volume = vol
                }
        }

        registerNetworkCallback()
        registerBatteryReceiver()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        return mediaSession
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent == null) {
            // Sticky restart after aggressive OS RAM pressure: restore last station automatically
            val last = PlaybackPersistence.loadLastStation(this)
            if (last != null && PlaybackPersistence.wasPlaying(this)) {
                PlaybackStateHolder.updateStation(last)
                val url = last.urlResolved.ifBlank { last.url }
                activeUrl = url
                fallbackUrl = last.url
                activeStationName = last.name
                activeCountry = last.country
                ensureForegroundStarted(last.name)
                startExoPlayback(url, last.name, last.country)
            } else {
                stopSelf()
            }
            return START_STICKY
        }

        when (intent.action) {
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
                    reconnectAttempts = 0
                    ensureForegroundStarted(name)
                    startExoPlayback(url, name, country)
                } else {
                    ensureForegroundStarted(activeStationName)
                }
            }
            ACTION_PAUSE -> {
                PlaybackPersistence.savePlayingIntent(this, false)
                cancelScheduledReconnect()
                sharedPlayer.pause()
                NightbandWidgetProvider.updateAllWidgets(this)
            }
            ACTION_RESUME -> {
                PlaybackPersistence.savePlayingIntent(this, true)
                if (sharedPlayer.mediaItemCount == 0) {
                    val last = PlaybackPersistence.loadLastStation(this)
                    val resumeUrl = activeUrl ?: last?.let { it.urlResolved.ifBlank { it.url } }
                    val resumeName = if (activeUrl != null) activeStationName else (last?.name ?: activeStationName)
                    val resumeCountry = if (activeUrl != null) activeCountry else (last?.country ?: activeCountry)
                    if (!resumeUrl.isNullOrBlank()) {
                        activeUrl = resumeUrl
                        activeStationName = resumeName
                        activeCountry = resumeCountry
                        ensureForegroundStarted(resumeName)
                        startExoPlayback(resumeUrl, resumeName, resumeCountry)
                    }
                } else {
                    ensureForegroundStarted(activeStationName)
                    sharedPlayer.prepare()
                    sharedPlayer.play()
                }
            }
            ACTION_STOP -> {
                PlaybackPersistence.savePlayingIntent(this, false)
                cancelScheduledReconnect()
                sharedPlayer.stop()
                PlaybackStateHolder.updatePlaying(false)
                PlaybackStateHolder.updateBuffering(false)
                NightbandWidgetProvider.updateAllWidgets(this)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_STICKY
    }

    private fun ensureForegroundStarted(stationName: String) {
        if (sharedPlayer.mediaItemCount == 0) {
            try {
                startForeground(NOTIFICATION_ID, createBootstrapNotification(stationName))
            } catch (e: Exception) {
                Log.w("RadioPlayerService", "Unable to start foreground immediately", e)
            }
        }
    }

    private fun buildMediaItem(url: String, name: String, country: String): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(name)
            .setArtist(country)
            .setStation(name)
            .setIsPlayable(true)
            .setIsBrowsable(false)
            .setMediaType(MediaMetadata.MEDIA_TYPE_RADIO_STATION)
            .build()
        return MediaItem.Builder()
            .setMediaId(url)
            .setUri(url)
            .setMediaMetadata(metadata)
            .build()
    }

    private fun startExoPlayback(url: String, name: String, country: String) {
        cancelScheduledReconnect()
        PlaybackStateHolder.updateError(null)
        PlaybackStateHolder.updateBuffering(true)

        val mediaItem = buildMediaItem(url, name, country)
        sharedPlayer.apply {
            stop()
            clearMediaItems()
            setMediaItem(mediaItem)
            volume = PlaybackStateHolder.playbackState.value.volume
            prepare()
            playWhenReady = true
        }
        NightbandWidgetProvider.updateAllWidgets(this)
    }

    private fun scheduleReconnect() {
        val url = activeUrl ?: return
        cancelScheduledReconnect()
        reconnectAttempts++
        val delayMs = when (reconnectAttempts) {
            1 -> 2_000L
            2 -> 5_000L
            else -> 10_000L
        }
        PlaybackStateHolder.updateError("Reconnecting stream ($reconnectAttempts/$MAX_RECONNECT_ATTEMPTS)…")
        val runnable = Runnable {
            if (PlaybackPersistence.wasPlaying(this@RadioPlayerService)) {
                startExoPlayback(url, activeStationName, activeCountry)
            }
        }
        reconnectRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs)
    }

    private fun cancelScheduledReconnect() {
        reconnectRunnable?.let { mainHandler.removeCallbacks(it) }
        reconnectRunnable = null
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
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    private fun createBootstrapNotification(stationName: String): Notification {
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
            .setContentText("Connecting live stream…")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(pendingIntent)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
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
                        if (sharedPlayer.isPlaying || sharedPlayer.playWhenReady) {
                            wasPlayingBeforeNetworkLoss = true
                            sharedPlayer.pause()
                            PlaybackStateHolder.updateError("Network lost — waiting to resume")
                            NightbandWidgetProvider.updateAllWidgets(this@RadioPlayerService)
                        }
                    }
                }

                override fun onAvailable(network: Network) {
                    mainHandler.post {
                        if (wasPlayingBeforeNetworkLoss) {
                            wasPlayingBeforeNetworkLoss = false
                            PlaybackStateHolder.updateError(null)
                            if (sharedPlayer.playbackState == Player.STATE_IDLE && !activeUrl.isNullOrBlank()) {
                                sharedPlayer.prepare()
                            }
                            sharedPlayer.play()
                            NightbandWidgetProvider.updateAllWidgets(this@RadioPlayerService)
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

    private fun registerBatteryReceiver() {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                NightbandWidgetProvider.updateAllWidgets(this@RadioPlayerService)
            }
        }
        batteryReceiver = receiver
        try {
            registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        } catch (e: Exception) {
            Log.w("RadioPlayerService", "Battery receiver registration failed", e)
        }
    }

    private fun startWidgetTicker() {
        if (widgetTickerJob?.isActive == true) return
        widgetTickerJob = serviceScope.launch {
            while (isActive) {
                delay(30_000L)
                NightbandWidgetProvider.updateAllWidgets(this@RadioPlayerService)
            }
        }
    }

    private fun stopWidgetTicker() {
        widgetTickerJob?.cancel()
        widgetTickerJob = null
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Keep playing uninterrupted if user swipes the app away from Recents
        val player = mediaSession?.player
        if (player == null || (!player.playWhenReady && !PlaybackPersistence.wasPlaying(this))) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        cancelScheduledReconnect()
        stopWidgetTicker()
        mainHandler.removeCallbacksAndMessages(null)
        serviceScope.cancel()
        batteryReceiver?.let {
            try {
                unregisterReceiver(it)
            } catch (_: Exception) {
            }
        }
        batteryReceiver = null
        networkCallback?.let { callback ->
            try {
                connectivityManager?.unregisterNetworkCallback(callback)
            } catch (_: Exception) {
            }
        }
        sharedPlayer.removeListener(playerListener)
        mediaSession?.release()
        mediaSession = null
        if (!PlaybackPersistence.wasPlaying(this)) {
            SharedPlayerManager.releasePlayer()
        }
        PlaybackStateHolder.updatePlaying(false)
        PlaybackStateHolder.updateBuffering(false)
        NightbandWidgetProvider.updateAllWidgets(this)
        super.onDestroy()
    }
}
