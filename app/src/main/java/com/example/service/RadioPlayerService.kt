package com.example.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.example.MainActivity
import com.example.NightbandApp
import com.example.R
import com.example.audio.AudioFxManager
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
    private var dozeReceiver: BroadcastReceiver? = null
    private var screenReceiver: BroadcastReceiver? = null
    private var widgetTickerJob: Job? = null
    private var watchdogJob: Job? = null
    private var fallbackLookupJob: Job? = null
    private var reconnectRunnable: Runnable? = null

    private var cpuWakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var isForegroundStarted = false
    private var wasPlayingBeforeNetworkLoss = false
    private var activeUrl: String? = null
    private var fallbackUrl: String? = null
    private var activeStationName: String = "Nightband Radio"
    private var activeCountry: String = "Live Stream"
    private var triedFallback = false
    private var reconnectAttempts = 0

    // Rolling stall detector & watchdog timestamps
    private var hasStartedCurrentStream = false
    private var bufferingSinceMs = 0L
    private val recentStallTimestamps = ArrayDeque<Long>(4)
    private var degradedActiveForCurrentStation = false
    @Volatile
    private var isInternalRestart = false

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            PlaybackStateHolder.updatePlaying(isPlaying)
            if (isPlaying) {
                hasStartedCurrentStream = true
                bufferingSinceMs = 0L
                reconnectAttempts = 0
                acquireScreenOffLocks()
                startWidgetTicker()
                startScreenOffWatchdog()
            } else {
                stopWidgetTicker()
                if (!PlaybackPersistence.wasPlaying(this@RadioPlayerService)) {
                    stopScreenOffWatchdog()
                    releaseScreenOffLocks()
                }
            }
            NightbandWidgetProvider.updateAllWidgets(this@RadioPlayerService)
        }

        @OptIn(UnstableApi::class)
        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            if (audioSessionId != C.AUDIO_SESSION_ID_UNSET && audioSessionId > 0) {
                AudioFxManager.attachToSession(this@RadioPlayerService, audioSessionId)
            }
        }

        @OptIn(UnstableApi::class)
        override fun onTracksChanged(tracks: Tracks) {
            var detectedBitrateKbps = 0
            for (group in tracks.groups) {
                if (group.type == C.TRACK_TYPE_AUDIO && group.isSelected) {
                    for (i in 0 until group.length) {
                        if (group.isTrackSelected(i)) {
                            val fmt = group.getTrackFormat(i)
                            if (fmt.bitrate != Format.NO_VALUE && fmt.bitrate > 0) {
                                detectedBitrateKbps = fmt.bitrate / 1000
                                break
                            }
                        }
                    }
                }
            }
            if (detectedBitrateKbps > 0) {
                val mode = PlaybackStateHolder.playbackState.value.adaptiveMode
                val note = when {
                    PlaybackStateHolder.playbackState.value.isFallbackActive ->
                        PlaybackStateHolder.playbackState.value.abrStatusNote
                    degradedActiveForCurrentStation ->
                        "ABR · Downshifted to ${detectedBitrateKbps} kbps"
                    mode == AdaptiveBitrateMode.LOW_BANDWIDTH ->
                        "Low-BW Cap · ${detectedBitrateKbps} kbps"
                    else -> PlaybackStateHolder.playbackState.value.abrStatusNote
                }
                PlaybackStateHolder.updateAdaptiveStatus(
                    activeBitrateKbps = detectedBitrateKbps,
                    note = note
                )
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            val reasonLabel = when (reason) {
                Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS -> "AUDIO_FOCUS_LOSS"
                Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY -> "BECOMING_NOISY"
                Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST -> "USER_REQUEST"
                Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE -> "REMOTE"
                Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM -> "END_OF_ITEM"
                else -> "REASON_$reason"
            }
            if (!playWhenReady && PlaybackPersistence.wasPlaying(this@RadioPlayerService)) {
                PlaybackStateHolder.recordDiagnostic("Paused ($reasonLabel)")
                if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS ||
                    reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY
                ) {
                    PlaybackPersistence.savePlayingIntent(this@RadioPlayerService, false)
                    stopScreenOffWatchdog()
                    releaseScreenOffLocks()
                }
            }
        }

        override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
            if (playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) {
                PlaybackStateHolder.recordDiagnostic("Suppressed (code=$playbackSuppressionReason)")
            }
        }

        @OptIn(UnstableApi::class)
        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_BUFFERING -> {
                    if (bufferingSinceMs == 0L) {
                        bufferingSinceMs = SystemClock.elapsedRealtime()
                    }
                    PlaybackStateHolder.updateBuffering(true)
                    if (hasStartedCurrentStream) {
                        PlaybackStateHolder.recordDiagnostic("Rebuffering")
                        recordRebufferStallAndAdapt()
                    }
                }
                Player.STATE_READY -> {
                    bufferingSinceMs = 0L
                    PlaybackStateHolder.updateBuffering(false)
                    reconnectAttempts = 0
                    PlaybackStateHolder.recordDiagnostic("Stream READY")
                    val sessionId = sharedPlayer.audioSessionId
                    if (sessionId != C.AUDIO_SESSION_ID_UNSET && sessionId > 0) {
                        AudioFxManager.attachToSession(this@RadioPlayerService, sessionId)
                    }
                }
                Player.STATE_ENDED -> {
                    bufferingSinceMs = 0L
                    PlaybackStateHolder.updateBuffering(false)
                    PlaybackStateHolder.updatePlaying(false)
                    PlaybackStateHolder.recordDiagnostic("Stream ENDED")
                    if (PlaybackPersistence.wasPlaying(this@RadioPlayerService)) {
                        scheduleReconnect()
                    } else {
                        stopScreenOffWatchdog()
                        releaseScreenOffLocks()
                    }
                }
                Player.STATE_IDLE -> {
                    bufferingSinceMs = 0L
                    PlaybackStateHolder.updateBuffering(false)
                    if (!isInternalRestart && PlaybackPersistence.wasPlaying(this@RadioPlayerService)) {
                        val pwr = sharedPlayer.playWhenReady
                        val err = sharedPlayer.playerError?.errorCodeName ?: "none"
                        PlaybackStateHolder.recordDiagnostic("Player IDLE (pwr=$pwr, err=$err)")
                        val url = activeUrl ?: PlaybackPersistence.loadLastStation(this@RadioPlayerService)
                            ?.let { it.urlResolved.ifBlank { it.url } }
                        if (!url.isNullOrBlank() && reconnectRunnable == null && isNetworkConnected()) {
                            scheduleIdleRecovery(url)
                        }
                    }
                }
            }
            NightbandWidgetProvider.updateAllWidgets(this@RadioPlayerService)
        }

        override fun onPlayerError(error: PlaybackException) {
            PlaybackStateHolder.recordDiagnostic("Error: ${error.errorCodeName}")
            if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                Log.w("RadioPlayerService", "Behind live window — seeking to live edge")
                sharedPlayer.seekToDefaultPosition()
                sharedPlayer.prepare()
                sharedPlayer.playWhenReady = true
                return
            }

            val fb = fallbackUrl
            if (!triedFallback && !fb.isNullOrBlank() && fb != activeUrl) {
                triedFallback = true
                Log.w("RadioPlayerService", "Primary stream failed, retrying fallback URL")
                startExoPlayback(fb, activeStationName, activeCountry)
            } else if (PlaybackPersistence.wasPlaying(this@RadioPlayerService)) {
                recordRebufferStallAndAdapt()
                scheduleReconnect()
            } else {
                Log.e("RadioPlayerService", "Playback error: ${error.errorCodeName}", error)
                PlaybackStateHolder.updateError("Stream unavailable (${error.errorCodeName})")
                stopScreenOffWatchdog()
                releaseScreenOffLocks()
                NightbandWidgetProvider.updateAllWidgets(this@RadioPlayerService)
            }
        }
    }

    companion object {
        const val NOTIFICATION_ID = 1001
        const val CHANNEL_ID = "nightband_media_playback_v2"
        private const val LEGACY_CHANNEL_ID = "nightband_playback_channel"
        const val ACTION_PLAY = "com.example.action.PLAY"
        const val ACTION_PAUSE = "com.example.action.PAUSE"
        const val ACTION_RESUME = "com.example.action.RESUME"
        const val ACTION_STOP = "com.example.action.STOP"
        const val EXTRA_STREAM_URL = "extra_stream_url"
        const val EXTRA_FALLBACK_URL = "extra_fallback_url"
        const val EXTRA_STATION_NAME = "extra_station_name"
        const val EXTRA_STATION_COUNTRY = "extra_station_country"

        private const val STALL_WINDOW_MS = 35_000L
        private const val STALL_THRESHOLD = 2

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

        fun restoreHqStream(context: Context) {
            val hq = PlaybackStateHolder.playbackState.value.originalHqStation ?: return
            PlaybackPersistence.saveStation(context, hq)
            PlaybackStateHolder.updateStation(hq, clearFallback = true)
            playStream(
                context = context,
                url = hq.urlResolved.ifBlank { hq.url },
                fallbackUrl = hq.url,
                name = hq.name,
                country = hq.country
            )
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
            PlaybackStateHolder.updateGuardStatus(cpuWakeLockActive = false, wifiLockActive = false)
            NightbandWidgetProvider.updateAllWidgets(context)
        }
    }

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        AudioFxManager.init(this)

        val notificationProvider = DefaultMediaNotificationProvider.Builder(this)
            .setChannelId(CHANNEL_ID)
            .setChannelName(R.string.notification_channel_name)
            .setNotificationId(NOTIFICATION_ID)
            .build()
        notificationProvider.setSmallIcon(android.R.drawable.ic_media_play)
        setMediaNotificationProvider(notificationProvider)

        sharedPlayer = SharedPlayerManager.getOrCreatePlayer(this)
        sharedPlayer.removeListener(playerListener)
        sharedPlayer.addListener(playerListener)

        val savedMode = PlaybackPersistence.loadAdaptiveMode(this)
        PlaybackStateHolder.updateAdaptiveStatus(mode = savedMode)
        SharedPlayerManager.setAudioEffectsActive(AudioFxManager.state.value.fxEnabled)
        SharedPlayerManager.setAdaptiveConstraints(savedMode, degradedConnection = false)

        val initialSession = sharedPlayer.audioSessionId
        if (initialSession != C.AUDIO_SESSION_ID_UNSET && initialSession > 0) {
            AudioFxManager.attachToSession(this, initialSession)
        }

        val sessionPendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val customStopCommand = SessionCommand(ACTION_STOP, Bundle.EMPTY)
        val stopButton = CommandButton.Builder()
            .setDisplayName("Stop")
            .setIconResId(R.drawable.ic_media_stop)
            .setSessionCommand(customStopCommand)
            .build()

        val sessionPlayer = object : ForwardingPlayer(sharedPlayer) {
            override fun getAvailableCommands(): Player.Commands {
                return super.getAvailableCommands()
                    .buildUpon()
                    .remove(Player.COMMAND_STOP)
                    .build()
            }

            override fun isCommandAvailable(command: Int): Boolean {
                if (command == Player.COMMAND_STOP) return false
                return super.isCommandAvailable(command)
            }

            override fun pause() {
                PlaybackPersistence.savePlayingIntent(this@RadioPlayerService, false)
                wasPlayingBeforeNetworkLoss = false
                cancelScheduledReconnect()
                stopScreenOffWatchdog()
                fallbackLookupJob?.cancel()
                super.pause()
                releaseScreenOffLocks()
                NightbandWidgetProvider.updateAllWidgets(this@RadioPlayerService)
            }

            override fun play() {
                PlaybackPersistence.savePlayingIntent(this@RadioPlayerService, true)
                acquireScreenOffLocks()
                startScreenOffWatchdog()
                if (mediaItemCount == 0 || playbackState == Player.STATE_IDLE) {
                    val last = PlaybackPersistence.loadLastStation(this@RadioPlayerService)
                    val resumeUrl = activeUrl ?: last?.let { it.urlResolved.ifBlank { it.url } }
                    val resumeName = if (activeUrl != null) activeStationName else (last?.name ?: activeStationName)
                    val resumeCountry = if (activeUrl != null) activeCountry else (last?.country ?: activeCountry)
                    if (!resumeUrl.isNullOrBlank()) {
                        activeUrl = resumeUrl
                        activeStationName = resumeName
                        activeCountry = resumeCountry
                        ensureForegroundStarted(resumeName)
                        startExoPlayback(resumeUrl, resumeName, resumeCountry)
                        return
                    }
                }
                ensureForegroundStarted(activeStationName)
                if (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) {
                    super.prepare()
                }
                super.play()
                NightbandWidgetProvider.updateAllWidgets(this@RadioPlayerService)
            }

            override fun stop() {
                val caller = mediaSession?.controllerForCurrentRequest?.packageName ?: "system"
                Log.w("RadioPlayerService", "Blocked external MediaSession stop() from $caller")
                PlaybackStateHolder.recordDiagnostic("Blocked stop ($caller)")
            }
        }

        mediaSession = MediaSession.Builder(this, sessionPlayer)
            .setSessionActivity(sessionPendingIntent)
            .setCustomLayout(listOf(stopButton))
            .setCallback(object : MediaSession.Callback {
                override fun onConnect(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo
                ): MediaSession.ConnectionResult {
                    val baseCommands = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS
                        .buildUpon()
                        .remove(Player.COMMAND_STOP)
                    if (session.isMediaNotificationController(controller)) {
                        baseCommands
                            .remove(Player.COMMAND_SEEK_TO_PREVIOUS)
                            .remove(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                            .remove(Player.COMMAND_SEEK_TO_NEXT)
                            .remove(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                    }
                    val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
                        .buildUpon()
                        .add(customStopCommand)
                        .build()
                    return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                        .setAvailablePlayerCommands(baseCommands.build())
                        .setAvailableSessionCommands(sessionCommands)
                        .build()
                }

                override fun onCustomCommand(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    customCommand: SessionCommand,
                    args: Bundle
                ): ListenableFuture<SessionResult> {
                    if (customCommand.customAction == ACTION_STOP) {
                        performExplicitStop()
                        return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                    }
                    return super.onCustomCommand(session, controller, customCommand, args)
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
        registerDozeReceiver()
        registerScreenReceiver()
        publishGuardStatus()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        return mediaSession
    }

    @OptIn(UnstableApi::class)
    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        // Never allow MediaSessionService to drop foreground priority while user still intends live playback
        // (for instance during transient screen-off socket stalls or reconnects).
        val keepForeground = startInForegroundRequired || PlaybackPersistence.wasPlaying(this)
        if (keepForeground && sharedPlayer.mediaItemCount > 0) {
            isForegroundStarted = true
        }
        super.onUpdateNotification(session, keepForeground)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent == null) {
            val last = PlaybackPersistence.loadLastStation(this)
            if (last != null && PlaybackPersistence.wasPlaying(this)) {
                PlaybackStateHolder.updateStation(last)
                val url = last.urlResolved.ifBlank { last.url }
                activeUrl = url
                fallbackUrl = last.url
                activeStationName = last.name
                activeCountry = last.country
                acquireScreenOffLocks()
                ensureForegroundStarted(last.name)
                startScreenOffWatchdog()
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
                    degradedActiveForCurrentStation = false
                    recentStallTimestamps.clear()
                    val mode = PlaybackPersistence.loadAdaptiveMode(this)
                    SharedPlayerManager.setAdaptiveConstraints(
                        mode = mode,
                        degradedConnection = mode == AdaptiveBitrateMode.LOW_BANDWIDTH
                    )
                    acquireScreenOffLocks()
                    ensureForegroundStarted(name)
                    startScreenOffWatchdog()
                    startExoPlayback(url, name, country)
                    maybePrefetchLowBandwidthStart(mode)
                } else {
                    ensureForegroundStarted(activeStationName)
                }
            }
            ACTION_PAUSE -> {
                PlaybackPersistence.savePlayingIntent(this, false)
                wasPlayingBeforeNetworkLoss = false
                cancelScheduledReconnect()
                stopScreenOffWatchdog()
                fallbackLookupJob?.cancel()
                sharedPlayer.pause()
                releaseScreenOffLocks()
                NightbandWidgetProvider.updateAllWidgets(this)
            }
            ACTION_RESUME -> {
                PlaybackPersistence.savePlayingIntent(this, true)
                acquireScreenOffLocks()
                startScreenOffWatchdog()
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
                performExplicitStop()
            }
        }
        return START_STICKY
    }

    private fun performExplicitStop() {
        PlaybackPersistence.savePlayingIntent(this, false)
        wasPlayingBeforeNetworkLoss = false
        cancelScheduledReconnect()
        stopScreenOffWatchdog()
        fallbackLookupJob?.cancel()
        sharedPlayer.stop()
        sharedPlayer.clearMediaItems()
        releaseScreenOffLocks()
        PlaybackStateHolder.updatePlaying(false)
        PlaybackStateHolder.updateBuffering(false)
        NightbandWidgetProvider.updateAllWidgets(this)
        isForegroundStarted = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun startScreenOffWatchdog() {
        if (watchdogJob?.isActive == true) return
        watchdogJob = serviceScope.launch {
            var lastBufferedPosMs = -1L
            var staleBufferTicks = 0
            while (isActive) {
                delay(8_000L)
                if (!PlaybackPersistence.wasPlaying(this@RadioPlayerService)) {
                    stopScreenOffWatchdog()
                    break
                }
                // Keep wake/Wi-Fi locks pinned while playback intent is active
                acquireScreenOffLocks()
                val url = activeUrl ?: PlaybackPersistence.loadLastStation(this@RadioPlayerService)
                    ?.let { it.urlResolved.ifBlank { it.url } }
                val state = sharedPlayer.playbackState
                val totalBufMs = sharedPlayer.totalBufferedDuration
                val bufferedPosMs = sharedPlayer.bufferedPosition

                if (state == Player.STATE_READY && sharedPlayer.isPlaying) {
                    if (lastBufferedPosMs >= 0L && totalBufMs < 4_000L && bufferedPosMs <= lastBufferedPosMs) {
                        staleBufferTicks++
                    } else {
                        staleBufferTicks = 0
                    }
                    lastBufferedPosMs = bufferedPosMs
                } else {
                    staleBufferTicks = 0
                    lastBufferedPosMs = -1L
                }

                val stuckBuffering = state == Player.STATE_BUFFERING &&
                    sharedPlayer.playWhenReady &&
                    bufferingSinceMs > 0L &&
                    SystemClock.elapsedRealtime() - bufferingSinceMs > 22_000L
                val preEmptyStall = staleBufferTicks >= 2

                if (sharedPlayer.playWhenReady &&
                    (state == Player.STATE_IDLE || state == Player.STATE_ENDED || stuckBuffering || preEmptyStall) &&
                    !url.isNullOrBlank() &&
                    reconnectRunnable == null &&
                    isNetworkConnected()
                ) {
                    staleBufferTicks = 0
                    lastBufferedPosMs = -1L
                    val reason = if (preEmptyStall) "pre-stall buf=${totalBufMs}ms" else "state=$state"
                    Log.w("RadioPlayerService", "Watchdog recovering stalled screen-off stream ($reason)")
                    PlaybackStateHolder.recordDiagnostic("Watchdog restart ($reason)")
                    ensureForegroundStarted(activeStationName)
                    startExoPlayback(url, activeStationName, activeCountry)
                }
            }
        }
    }

    private fun stopScreenOffWatchdog() {
        watchdogJob?.cancel()
        watchdogJob = null
    }

    private fun maybePrefetchLowBandwidthStart(mode: AdaptiveBitrateMode) {
        if (mode != AdaptiveBitrateMode.LOW_BANDWIDTH) return
        val current = PlaybackStateHolder.playbackState.value.currentStation ?: return
        if (current.bitrate in 1..48 || current.urlResolved.contains(".m3u8", ignoreCase = true)) return
        attemptLowBitrateMirrorSwitch(current, reasonLabel = "Low-BW Mode")
    }

    private fun recordRebufferStallAndAdapt() {
        val state = PlaybackStateHolder.playbackState.value
        if (state.adaptiveMode == AdaptiveBitrateMode.HIGH_QUALITY) return

        val now = SystemClock.elapsedRealtime()
        recentStallTimestamps.addLast(now)
        while (recentStallTimestamps.isNotEmpty() && now - recentStallTimestamps.first() > STALL_WINDOW_MS) {
            recentStallTimestamps.removeFirst()
        }

        if (recentStallTimestamps.size >= STALL_THRESHOLD && !degradedActiveForCurrentStation) {
            degradedActiveForCurrentStation = true
            SharedPlayerManager.setAdaptiveConstraints(
                mode = state.adaptiveMode,
                degradedConnection = true
            )
            PlaybackStateHolder.updateAdaptiveStatus(
                note = "Poor connection · Adaptive guard active"
            )
            val current = state.currentStation
            if (current != null && !state.isFallbackActive) {
                attemptLowBitrateMirrorSwitch(current, reasonLabel = "Poor signal")
            }
        }
    }

    private fun attemptLowBitrateMirrorSwitch(station: StationEntity, reasonLabel: String) {
        if (fallbackLookupJob?.isActive == true) return
        fallbackLookupJob = serviceScope.launch {
            val repo = (application as? NightbandApp)?.repository ?: return@launch
            val lower = repo.findLowBitrateFallback(station, maxBitrateKbps = 64)
            if (lower != null && PlaybackPersistence.wasPlaying(this@RadioPlayerService)) {
                val lowerUrl = lower.urlResolved.ifBlank { lower.url }
                if (lowerUrl != activeUrl) {
                    activeUrl = lowerUrl
                    fallbackUrl = lower.url
                    activeStationName = lower.name
                    activeCountry = lower.country
                    triedFallback = false
                    PlaybackPersistence.saveStation(this@RadioPlayerService, lower)
                    PlaybackStateHolder.activateLowBitrateFallback(
                        originalHq = station,
                        fallback = lower,
                        note = "$reasonLabel · Switched to ${lower.bitrate} kbps"
                    )
                    startExoPlayback(lowerUrl, lower.name, lower.country)
                }
            }
        }
    }

    private fun acquireScreenOffLocks() {
        try {
            if (cpuWakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                cpuWakeLock = pm?.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    "Nightband::PlaybackWakeLock"
                )?.apply {
                    setReferenceCounted(false)
                }
            }
            cpuWakeLock?.acquire(12 * 60 * 60 * 1000L)
        } catch (e: Exception) {
            Log.w("RadioPlayerService", "Unable to acquire PartialWakeLock", e)
        }

        try {
            if (wifiLock == null) {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                // FULL_LOW_LATENCY is only active while the app is foreground AND the screen is on,
                // so it does nothing for a screen-off radio. HIGH_PERF stays active with the screen off.
                @Suppress("DEPRECATION")
                val lockMode = WifiManager.WIFI_MODE_FULL_HIGH_PERF
                wifiLock = wm?.createWifiLock(lockMode, "Nightband::PlaybackWifiLock")?.apply {
                    setReferenceCounted(false)
                }
            }
            if (wifiLock?.isHeld == false) {
                wifiLock?.acquire()
            }
        } catch (e: Exception) {
            Log.w("RadioPlayerService", "Unable to acquire WifiLock", e)
        }
        publishGuardStatus()
    }

    private fun releaseScreenOffLocks() {
        try {
            if (cpuWakeLock?.isHeld == true) {
                cpuWakeLock?.release()
            }
        } catch (_: Exception) {
        }
        try {
            if (wifiLock?.isHeld == true) {
                wifiLock?.release()
            }
        } catch (_: Exception) {
        }
        publishGuardStatus()
    }

    private fun publishGuardStatus() {
        PlaybackStateHolder.updateGuardStatus(
            cpuWakeLockActive = cpuWakeLock?.isHeld == true,
            wifiLockActive = wifiLock?.isHeld == true
        )
    }

    private fun ensureForegroundStarted(stationName: String) {
        if (!isForegroundStarted) {
            try {
                val notification = createBootstrapNotification(stationName)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceCompat.startForeground(
                        this,
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                    )
                } else {
                    startForeground(NOTIFICATION_ID, notification)
                }
                isForegroundStarted = true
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
        hasStartedCurrentStream = false
        bufferingSinceMs = SystemClock.elapsedRealtime()
        PlaybackStateHolder.updateError(null)
        PlaybackStateHolder.updateBuffering(true)

        val mediaItem = buildMediaItem(url, name, country)
        isInternalRestart = true
        try {
            sharedPlayer.apply {
                if (playbackState != Player.STATE_IDLE) {
                    stop()
                }
                setMediaItem(mediaItem)
                volume = PlaybackStateHolder.playbackState.value.volume
                prepare()
                playWhenReady = true
            }
        } finally {
            isInternalRestart = false
        }
        NightbandWidgetProvider.updateAllWidgets(this)
    }

    private fun scheduleIdleRecovery(url: String) {
        cancelScheduledReconnect()
        val runnable = Runnable {
            reconnectRunnable = null
            if (PlaybackPersistence.wasPlaying(this@RadioPlayerService) &&
                sharedPlayer.playbackState == Player.STATE_IDLE &&
                isNetworkConnected()
            ) {
                acquireScreenOffLocks()
                ensureForegroundStarted(activeStationName)
                PlaybackStateHolder.recordDiagnostic("Fast IDLE recovery")
                startExoPlayback(url, activeStationName, activeCountry)
            }
        }
        reconnectRunnable = runnable
        mainHandler.postDelayed(runnable, 600L)
    }

    private fun scheduleReconnect() {
        val url = activeUrl ?: return
        if (!PlaybackPersistence.wasPlaying(this)) return
        cancelScheduledReconnect()
        acquireScreenOffLocks()
        ensureForegroundStarted(activeStationName)
        reconnectAttempts++
        val delayMs = when (reconnectAttempts) {
            1 -> 2_000L
            2 -> 4_000L
            3 -> 8_000L
            4 -> 15_000L
            else -> 30_000L
        }
        PlaybackStateHolder.updateError("Reconnecting stream (attempt $reconnectAttempts)…")
        val runnable = Runnable {
            reconnectRunnable = null
            if (PlaybackPersistence.wasPlaying(this@RadioPlayerService)) {
                if (isNetworkConnected()) {
                    startExoPlayback(url, activeStationName, activeCountry)
                } else {
                    wasPlayingBeforeNetworkLoss = true
                    PlaybackStateHolder.updateError("Waiting for network — screen-off lock active")
                }
            }
        }
        reconnectRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs)
    }

    private fun cancelScheduledReconnect() {
        reconnectRunnable?.let { mainHandler.removeCallbacks(it) }
        reconnectRunnable = null
    }

    private fun isNetworkConnected(): Boolean {
        val cm = connectivityManager ?: (getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)
            ?: return true
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            manager?.deleteNotificationChannel(LEGACY_CHANNEL_ID)
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_description)
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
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
            .setContentText("Streaming live audio…")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(pendingIntent)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun registerNetworkCallback() {
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            connectivityManager = cm
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onLost(network: Network) {
                    mainHandler.post {
                        if (isNetworkConnected()) {
                            return@post
                        }
                        if (PlaybackPersistence.wasPlaying(this@RadioPlayerService)) {
                            wasPlayingBeforeNetworkLoss = true
                            acquireScreenOffLocks()
                            ensureForegroundStarted(activeStationName)
                            PlaybackStateHolder.recordDiagnostic("Default net lost")
                            PlaybackStateHolder.updateError("Network paused — waiting to auto-resume")
                            NightbandWidgetProvider.updateAllWidgets(this@RadioPlayerService)
                        }
                    }
                }

                override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
                    mainHandler.post {
                        if (blocked) {
                            if (PlaybackPersistence.wasPlaying(this@RadioPlayerService)) {
                                wasPlayingBeforeNetworkLoss = true
                                acquireScreenOffLocks()
                                PlaybackStateHolder.recordDiagnostic("Default net blocked")
                                PlaybackStateHolder.updateError("Background network blocked — waiting")
                            }
                        } else if (wasPlayingBeforeNetworkLoss &&
                            PlaybackPersistence.wasPlaying(this@RadioPlayerService)
                        ) {
                            PlaybackStateHolder.recordDiagnostic("Default net unblocked")
                            resumeAfterNetworkReady()
                        }
                    }
                }

                override fun onAvailable(network: Network) {
                    mainHandler.post {
                        if (wasPlayingBeforeNetworkLoss && PlaybackPersistence.wasPlaying(this@RadioPlayerService)) {
                            PlaybackStateHolder.recordDiagnostic("Default net available")
                            resumeAfterNetworkReady()
                        }
                    }
                }
            }
            networkCallback = callback
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                cm.registerDefaultNetworkCallback(callback)
            } else {
                val request = NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build()
                cm.registerNetworkCallback(request, callback)
            }
        } catch (e: Exception) {
            Log.w("RadioPlayerService", "NetworkCallback registration failed", e)
        }
    }

    private fun resumeAfterNetworkReady() {
        wasPlayingBeforeNetworkLoss = false
        reconnectAttempts = 0
        PlaybackStateHolder.updateError(null)
        acquireScreenOffLocks()
        ensureForegroundStarted(activeStationName)
        if (!sharedPlayer.isPlaying) {
            val url = activeUrl
            if ((sharedPlayer.playbackState == Player.STATE_IDLE || sharedPlayer.playbackState == Player.STATE_ENDED) &&
                !url.isNullOrBlank()
            ) {
                startExoPlayback(url, activeStationName, activeCountry)
            } else {
                sharedPlayer.prepare()
                sharedPlayer.play()
            }
        }
        NightbandWidgetProvider.updateAllWidgets(this)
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

    private fun registerDozeReceiver() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (PlaybackPersistence.wasPlaying(this@RadioPlayerService)) {
                    val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                    val idle = pm?.isDeviceIdleMode == true
                    val saver = pm?.isPowerSaveMode == true
                    PlaybackStateHolder.recordDiagnostic("Power/Doze (idle=$idle, saver=$saver)")
                    acquireScreenOffLocks()
                    val url = activeUrl
                    if (!sharedPlayer.isPlaying && !url.isNullOrBlank() && isNetworkConnected()) {
                        ensureForegroundStarted(activeStationName)
                        startExoPlayback(url, activeStationName, activeCountry)
                    }
                }
            }
        }
        dozeReceiver = receiver
        try {
            val filter = IntentFilter().apply {
                addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
                addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            }
            registerReceiver(receiver, filter)
        } catch (e: Exception) {
            Log.w("RadioPlayerService", "Doze receiver registration failed", e)
        }
    }

    private fun registerScreenReceiver() {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (!PlaybackPersistence.wasPlaying(this@RadioPlayerService)) return
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> {
                        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                        val idle = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) pm?.isDeviceIdleMode == true else false
                        val saver = pm?.isPowerSaveMode == true
                        val nm = getSystemService(NotificationManager::class.java)
                        val nmEnabled = nm?.areNotificationsEnabled() ?: true
                        val sysNotif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                            try {
                                nm?.activeNotifications?.any { it.id == NOTIFICATION_ID } == true
                            } catch (_: Exception) {
                                false
                            }
                        } else {
                            true
                        }
                        val notifOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            ContextCompat.checkSelfPermission(
                                this@RadioPlayerService,
                                Manifest.permission.POST_NOTIFICATIONS
                            ) == PackageManager.PERMISSION_GRANTED
                        } else {
                            true
                        }
                        val bufMs = sharedPlayer.totalBufferedDuration
                        PlaybackStateHolder.recordDiagnostic(
                            "Screen OFF (fg=$isForegroundStarted, sysNotif=$sysNotif, notif=$notifOk/$nmEnabled, idle=$idle, saver=$saver, buf=${bufMs}ms)"
                        )
                        acquireScreenOffLocks()
                        ensureForegroundStarted(activeStationName)
                        startScreenOffWatchdog()
                    }
                    Intent.ACTION_SCREEN_ON -> {
                        PlaybackStateHolder.recordDiagnostic("Screen ON")
                        acquireScreenOffLocks()
                    }
                }
            }
        }
        screenReceiver = receiver
        try {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            }
            registerReceiver(receiver, filter)
        } catch (e: Exception) {
            Log.w("RadioPlayerService", "Screen receiver registration failed", e)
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
        val player = mediaSession?.player
        if (player == null || (!player.playWhenReady && !PlaybackPersistence.wasPlaying(this))) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        cancelScheduledReconnect()
        stopScreenOffWatchdog()
        fallbackLookupJob?.cancel()
        stopWidgetTicker()
        releaseScreenOffLocks()
        mainHandler.removeCallbacksAndMessages(null)
        serviceScope.cancel()
        batteryReceiver?.let {
            try {
                unregisterReceiver(it)
            } catch (_: Exception) {
            }
        }
        batteryReceiver = null
        dozeReceiver?.let {
            try {
                unregisterReceiver(it)
            } catch (_: Exception) {
            }
        }
        dozeReceiver = null
        screenReceiver?.let {
            try {
                unregisterReceiver(it)
            } catch (_: Exception) {
            }
        }
        screenReceiver = null
        networkCallback?.let { callback ->
            try {
                connectivityManager?.unregisterNetworkCallback(callback)
            } catch (_: Exception) {
            }
        }
        isForegroundStarted = false
        sharedPlayer.removeListener(playerListener)
        mediaSession?.release()
        mediaSession = null
        if (!PlaybackPersistence.wasPlaying(this)) {
            AudioFxManager.release()
            SharedPlayerManager.releasePlayer()
        }
        PlaybackStateHolder.updatePlaying(false)
        PlaybackStateHolder.updateBuffering(false)
        NightbandWidgetProvider.updateAllWidgets(this)
        super.onDestroy()
    }
}
