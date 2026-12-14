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
import android.media.AudioManager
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
import androidx.media3.datasource.DataSourceException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.example.MainActivity
import com.example.R
import com.example.audio.AudioFxManager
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
import java.io.IOException

class RadioPlayerService : MediaSessionService() {

    private var exoPlayer: ExoPlayer? = null
    private var aospPlayer: SystemMediaPlayerAdapter? = null
    private var activePlayer: Player? = null
    private var usingExoPlayer: Boolean = false
    private var aospFailedForCurrentStation: Boolean = false

    private var mediaSession: MediaSession? = null
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var batteryReceiver: BroadcastReceiver? = null
    private var screenReceiver: BroadcastReceiver? = null
    private var widgetTickerJob: Job? = null
    private var reconnectRunnable: Runnable? = null
    private var focusRegainRunnable: Runnable? = null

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
    private var hasStartedCurrentStream = false

    @Volatile
    private var isInternalRestart = false

    private fun diagStateSnapshot(): String {
        val bufMs = if (usingExoPlayer) exoPlayer?.totalBufferedDuration ?: -1L else -1L
        val pwr = activePlayer?.playWhenReady
        val stateName = when (activePlayer?.playbackState) {
            Player.STATE_IDLE -> "IDLE"
            Player.STATE_BUFFERING -> "BUFFERING"
            Player.STATE_READY -> "READY"
            Player.STATE_ENDED -> "ENDED"
            else -> "NONE"
        }
        return "state=$stateName, buf=${bufMs}ms, pwr=$pwr, fg=$isForegroundStarted, cpuWL=${cpuWakeLock?.isHeld == true}, wifiWL=${wifiLock?.isHeld == true}, wasPlay=${PlaybackPersistence.wasPlaying(this)}, net=${isNetworkConnected()}"
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            Log.i(DIAG_TAG, "onIsPlayingChanged(isPlaying=$isPlaying) | ${diagStateSnapshot()}")
            PlaybackStateHolder.updatePlaying(isPlaying)
            if (isPlaying) {
                hasStartedCurrentStream = true
                reconnectAttempts = 0
                acquireScreenOffLocks()
                startWidgetTicker()
                publishBufferHealth()
            } else {
                stopWidgetTicker()
                if (!PlaybackPersistence.wasPlaying(this@RadioPlayerService)) {
                    releaseScreenOffLocks()
                }
            }
            NightbandWidgetProvider.updateAllWidgets(this@RadioPlayerService)
        }

        override fun onIsLoadingChanged(isLoading: Boolean) {
            Log.i(DIAG_TAG, "onIsLoadingChanged(isLoading=$isLoading) | ${diagStateSnapshot()}")
            if (!isLoading && hasStartedCurrentStream && PlaybackPersistence.wasPlaying(this@RadioPlayerService)) {
                val bufMs = if (usingExoPlayer) exoPlayer?.totalBufferedDuration ?: 0L else 0L
                PlaybackStateHolder.recordDiagnostic("Loader stopped (buf=${bufMs}ms)")
            }
        }

        @OptIn(UnstableApi::class)
        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            Log.i(DIAG_TAG, "onAudioSessionIdChanged(id=$audioSessionId)")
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
                val note = when (mode) {
                    AdaptiveBitrateMode.LOW_BANDWIDTH -> "Low-BW Cap · $detectedBitrateKbps kbps"
                    else -> PlaybackStateHolder.playbackState.value.abrStatusNote
                }
                PlaybackStateHolder.updateAdaptiveStatus(
                    activeBitrateKbps = detectedBitrateKbps,
                    note = note
                )
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (playWhenReady) cancelFocusRegainCheck()
            val reasonLabel = when (reason) {
                Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS -> "AUDIO_FOCUS_LOSS"
                Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY -> "BECOMING_NOISY"
                Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST -> "USER_REQUEST"
                Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE -> "REMOTE"
                Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM -> "END_OF_ITEM"
                else -> "REASON_$reason"
            }
            Log.i(
                DIAG_TAG,
                "onPlayWhenReadyChanged(playWhenReady=$playWhenReady, reason=$reasonLabel) | ${diagStateSnapshot()}"
            )
            if (!playWhenReady && PlaybackPersistence.wasPlaying(this@RadioPlayerService)) {
                PlaybackStateHolder.recordDiagnostic("Paused ($reasonLabel)")
                if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS) {
                    scheduleFocusRegainCheck(0)
                } else if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY) {
                    PlaybackPersistence.savePlayingIntent(this@RadioPlayerService, false)
                    releaseScreenOffLocks()
                }
            }
        }

        override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
            Log.w(DIAG_TAG, "onPlaybackSuppressionReasonChanged(code=$playbackSuppressionReason) | ${diagStateSnapshot()}")
            if (playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) {
                PlaybackStateHolder.recordDiagnostic("Suppressed (code=$playbackSuppressionReason)")
            }
        }

        @OptIn(UnstableApi::class)
        override fun onPlaybackStateChanged(playbackState: Int) {
            val stateName = when (playbackState) {
                Player.STATE_BUFFERING -> "BUFFERING"
                Player.STATE_READY -> "READY"
                Player.STATE_ENDED -> "ENDED"
                Player.STATE_IDLE -> "IDLE"
                else -> "UNKNOWN_$playbackState"
            }
            Log.i(DIAG_TAG, "onPlaybackStateChanged($stateName) | ${diagStateSnapshot()}")

            when (playbackState) {
                Player.STATE_BUFFERING -> {
                    PlaybackStateHolder.updateBuffering(true)
                    if (hasStartedCurrentStream) {
                        val bufDetail = if (usingExoPlayer) {
                            "Exo, buf=${exoPlayer?.totalBufferedDuration ?: 0L}ms"
                        } else {
                            "AOSP"
                        }
                        PlaybackStateHolder.recordDiagnostic("Rebuffering ($bufDetail)")
                    }
                }
                Player.STATE_READY -> {
                    PlaybackStateHolder.updateBuffering(false)
                    PlaybackStateHolder.updateError(null)
                    reconnectAttempts = 0
                    val readyDetail = if (usingExoPlayer) {
                        "Exo, buf=${exoPlayer?.totalBufferedDuration ?: 0L}ms"
                    } else {
                        "AOSP"
                    }
                    PlaybackStateHolder.recordDiagnostic("Stream READY ($readyDetail)")
                    publishBufferHealth()
                    val sessionId = currentAudioSessionId()
                    if (sessionId != C.AUDIO_SESSION_ID_UNSET && sessionId > 0) {
                        AudioFxManager.attachToSession(this@RadioPlayerService, sessionId)
                    }
                }
                Player.STATE_ENDED -> {
                    PlaybackStateHolder.updateBuffering(false)
                    PlaybackStateHolder.updatePlaying(false)
                    PlaybackStateHolder.updateBufferHealth("Standby")
                    PlaybackStateHolder.recordDiagnostic("Stream ENDED (${engineTag()})")
                    if (PlaybackPersistence.wasPlaying(this@RadioPlayerService)) {
                        scheduleReconnect()
                    } else {
                        releaseScreenOffLocks()
                    }
                }
                Player.STATE_IDLE -> {
                    PlaybackStateHolder.updateBuffering(false)
                    val player = activePlayer
                    if (!isInternalRestart &&
                        player != null &&
                        PlaybackPersistence.wasPlaying(this@RadioPlayerService)
                    ) {
                        val pwr = player.playWhenReady
                        val err = player.playerError?.errorCodeName ?: "none"
                        PlaybackStateHolder.recordDiagnostic("Player IDLE (${engineTag()}, pwr=$pwr, err=$err)")
                        val url = activeUrl ?: PlaybackPersistence.loadLastStation(this@RadioPlayerService)
                            ?.let { it.urlResolved.ifBlank { it.url } }
                        if (!url.isNullOrBlank() && reconnectRunnable == null) {
                            scheduleIdleRecovery(url)
                        }
                    }
                }
            }
            NightbandWidgetProvider.updateAllWidgets(this@RadioPlayerService)
        }

        @OptIn(UnstableApi::class)
        override fun onPlayerError(error: PlaybackException) {
            val rootCause = generateSequence<Throwable>(error) { it.cause }.lastOrNull()
            val rootSummary = if (rootCause != null && rootCause !== error) {
                "${rootCause.javaClass.simpleName}: ${rootCause.message ?: ""}"
            } else {
                error.message ?: error.errorCodeName
            }
            Log.e(
                DIAG_TAG,
                "onPlayerError(code=${error.errorCode}/${error.errorCodeName}, root=$rootSummary) | ${diagStateSnapshot()}",
                error
            )
            PlaybackStateHolder.recordDiagnostic(
                "Error (${engineTag()}): ${error.errorCodeName} [$rootSummary]"
            )

            val causeIo = error.cause as? IOException
            val isLiveWindowOrRange = error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW ||
                error.errorCode == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE ||
                (causeIo != null && DataSourceException.isCausedByPositionOutOfRange(causeIo))
            if (isLiveWindowOrRange && usingExoPlayer) {
                Log.w(DIAG_TAG, "Live edge reset (${error.errorCodeName})")
                PlaybackStateHolder.recordDiagnostic("Live-edge seekToDefaultPosition")
                activePlayer?.let { p ->
                    p.seekToDefaultPosition()
                    p.prepare()
                    p.playWhenReady = true
                }
                return
            }

            // In Auto (AOSP) mode, fall back to Media3 ExoPlayer if AOSP rejects a stream format
            val engineMode = PlaybackPersistence.loadEngineMode(this@RadioPlayerService)
            if (!usingExoPlayer &&
                engineMode == StreamEngineMode.AUTO_AOSP &&
                !aospFailedForCurrentStation &&
                PlaybackPersistence.wasPlaying(this@RadioPlayerService)
            ) {
                val url = activeUrl
                if (!url.isNullOrBlank()) {
                    aospFailedForCurrentStation = true
                    PlaybackStateHolder.recordDiagnostic("AOSP error -> Media3 Exo fallback")
                    startStreamPlayback(url, activeStationName, activeCountry, forceExoPlayer = true)
                    return
                }
            }

            val fb = fallbackUrl
            if (!triedFallback && !fb.isNullOrBlank() && fb != activeUrl) {
                triedFallback = true
                Log.w(DIAG_TAG, "Primary stream failed, retrying station fallback URL")
                startStreamPlayback(fb, activeStationName, activeCountry)
            } else if (PlaybackPersistence.wasPlaying(this@RadioPlayerService)) {
                scheduleReconnect()
            } else {
                Log.e(DIAG_TAG, "Playback stopped on error: ${error.errorCodeName}", error)
                PlaybackStateHolder.updateError("Stream unavailable (${error.errorCodeName})")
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
        const val ACTION_SWITCH_ENGINE = "com.example.action.SWITCH_ENGINE"
        const val EXTRA_STREAM_URL = "extra_stream_url"
        const val EXTRA_FALLBACK_URL = "extra_fallback_url"
        const val EXTRA_STATION_NAME = "extra_station_name"
        const val EXTRA_STATION_COUNTRY = "extra_station_country"

        private const val DIAG_TAG = "NightbandDiag"
        private const val WAKE_LOCK_TAG = "com.aistudio.nightband.ntbnd:PlaybackWakeLock"
        private const val WIFI_LOCK_TAG = "com.aistudio.nightband.ntbnd:PlaybackWifiLock"

        private const val FOCUS_REGAIN_POLL_MS = 3_000L
        private const val FOCUS_REGAIN_MAX_ATTEMPTS = 15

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

        fun switchEngine(context: Context, mode: StreamEngineMode) {
            PlaybackPersistence.saveEngineMode(context, mode)
            PlaybackStateHolder.updateEngineMode(mode)
            val intent = Intent(context, RadioPlayerService::class.java).apply {
                action = ACTION_SWITCH_ENGINE
            }
            try {
                if (PlaybackPersistence.wasPlaying(context)) {
                    ContextCompat.startForegroundService(context, intent)
                } else {
                    val label = if (mode == StreamEngineMode.EXOPLAYER_OKHTTP) {
                        "Media3 Exo"
                    } else {
                        "AOSP Direct"
                    }
                    PlaybackStateHolder.updateActiveEngine(label)
                }
            } catch (e: Exception) {
                Log.w("RadioPlayerService", "Failed to notify engine switch", e)
            }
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
        Log.i(DIAG_TAG, "Service onCreate | whitelist=${isBatteryWhitelisted()}, sdk=${Build.VERSION.SDK_INT}")
        PlaybackStateHolder.recordDiagnostic("Service created")
        createNotificationChannel()
        AudioFxManager.init(this)

        val notificationProvider = DefaultMediaNotificationProvider.Builder(this)
            .setChannelId(CHANNEL_ID)
            .setChannelName(R.string.notification_channel_name)
            .setNotificationId(NOTIFICATION_ID)
            .build()
        notificationProvider.setSmallIcon(android.R.drawable.ic_media_play)
        setMediaNotificationProvider(notificationProvider)

        val savedAdaptiveMode = PlaybackPersistence.loadAdaptiveMode(this)
        val savedEngineMode = PlaybackPersistence.loadEngineMode(this)
        PlaybackStateHolder.updateAdaptiveStatus(mode = savedAdaptiveMode)
        PlaybackStateHolder.updateEngineMode(savedEngineMode)

        val lastStationUrl = PlaybackPersistence.loadLastStation(this)?.let {
            it.urlResolved.ifBlank { it.url }
        }
        val initialPlayer = ensureActiveEngine(shouldUseExoPlayer(lastStationUrl))

        val initialSession = currentAudioSessionId()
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
        val customPlayCommand = SessionCommand(ACTION_PLAY, Bundle.EMPTY)
        val customSwitchEngineCommand = SessionCommand(ACTION_SWITCH_ENGINE, Bundle.EMPTY)
        val stopButton = CommandButton.Builder()
            .setDisplayName("Stop")
            .setIconResId(R.drawable.ic_media_stop)
            .setSessionCommand(customStopCommand)
            .build()

        mediaSession = MediaSession.Builder(this, wrapForMediaSession(initialPlayer))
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
                        .add(customPlayCommand)
                        .add(customSwitchEngineCommand)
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
                    return when (customCommand.customAction) {
                        ACTION_PLAY -> {
                            val url = args.getString(EXTRA_STREAM_URL)
                            val fbUrl = args.getString(EXTRA_FALLBACK_URL)
                            val name = args.getString(EXTRA_STATION_NAME) ?: "Nightband Radio"
                            val country = args.getString(EXTRA_STATION_COUNTRY) ?: "Live Stream"
                            handlePlayCommand(url, fbUrl, name, country)
                            Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                        }
                        ACTION_SWITCH_ENGINE -> {
                            handleSwitchEngineCommand()
                            Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                        }
                        ACTION_STOP -> {
                            performExplicitStop()
                            Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                        }
                        else -> super.onCustomCommand(session, controller, customCommand, args)
                    }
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
                    activePlayer?.volume = vol
                }
        }

        registerNetworkCallback()
        registerBatteryReceiver()
        registerScreenReceiver()
        publishGuardStatus()
    }

    private fun engineTag(): String = if (usingExoPlayer) "Exo" else "AOSP"

    @OptIn(UnstableApi::class)
    private fun currentAudioSessionId(): Int {
        return exoPlayer?.audioSessionId
            ?: aospPlayer?.currentAudioSessionId()
            ?: C.AUDIO_SESSION_ID_UNSET
    }

    private fun shouldUseExoPlayer(url: String?, forceExoPlayer: Boolean = false): Boolean {
        if (forceExoPlayer || aospFailedForCurrentStation) return true
        return when (PlaybackPersistence.loadEngineMode(this)) {
            StreamEngineMode.EXOPLAYER_OKHTTP -> true
            StreamEngineMode.AOSP_MEDIA_PLAYER -> false
            StreamEngineMode.AUTO_AOSP -> {
                val adaptive = PlaybackPersistence.loadAdaptiveMode(this)
                val isHls = url?.contains(".m3u8", ignoreCase = true) == true
                isHls || adaptive == AdaptiveBitrateMode.LOW_BANDWIDTH
            }
        }
    }

    @OptIn(UnstableApi::class)
    private fun ensureActiveEngine(useExo: Boolean): Player {
        val current = activePlayer
        if (current != null && usingExoPlayer == useExo) {
            return current
        }

        isInternalRestart = true
        try {
            var resolvedExo = useExo
            if (resolvedExo) {
                try {
                    aospPlayer?.let { oldAosp ->
                        oldAosp.removeListener(playerListener)
                        oldAosp.release()
                    }
                    aospPlayer = null

                    SharedPlayerManager.onStreamDiagnostic = { msg ->
                        PlaybackStateHolder.recordDiagnostic(msg)
                    }
                    val exo = SharedPlayerManager.getOrCreatePlayer(this).also { player ->
                        player.removeListener(playerListener)
                        player.addListener(playerListener)
                        player.volume = PlaybackStateHolder.playbackState.value.volume
                    }
                    val adaptiveMode = PlaybackPersistence.loadAdaptiveMode(this)
                    SharedPlayerManager.setAudioEffectsActive(AudioFxManager.state.value.fxEnabled)
                    SharedPlayerManager.setAdaptiveConstraints(
                        mode = adaptiveMode,
                        degradedConnection = adaptiveMode == AdaptiveBitrateMode.LOW_BANDWIDTH
                    )

                    exoPlayer = exo
                    activePlayer = exo
                    usingExoPlayer = true
                    PlaybackStateHolder.updateActiveEngine("Media3 Exo")
                    PlaybackStateHolder.recordDiagnostic("Engine -> Media3 Exo")
                } catch (t: Throwable) {
                    Log.e("RadioPlayerService", "ExoPlayer init failed; falling back to AOSP Direct", t)
                    PlaybackStateHolder.recordDiagnostic("Exo init failed (${t.javaClass.simpleName}) -> AOSP")
                    SharedPlayerManager.releasePlayer()
                    exoPlayer = null
                    resolvedExo = false
                }
            }
            if (!resolvedExo) {
                exoPlayer?.let { oldExo ->
                    oldExo.removeListener(playerListener)
                }
                SharedPlayerManager.releasePlayer()
                exoPlayer = null

                val aosp = SystemMediaPlayerAdapter(this).apply {
                    onAudioSessionReady = { sid ->
                        if (sid > 0) {
                            AudioFxManager.attachToSession(this@RadioPlayerService, sid)
                        }
                    }
                    onDiagnosticEvent = { msg ->
                        PlaybackStateHolder.recordDiagnostic(msg)
                    }
                    addListener(playerListener)
                    volume = PlaybackStateHolder.playbackState.value.volume
                }

                aospPlayer = aosp
                activePlayer = aosp
                usingExoPlayer = false
                PlaybackStateHolder.updateActiveEngine("AOSP Direct")
                PlaybackStateHolder.recordDiagnostic("Engine -> AOSP Direct")
            }

            val next = activePlayer!!
            mediaSession?.player = wrapForMediaSession(next)
            return next
        } finally {
            isInternalRestart = false
        }
    }

    private fun wrapForMediaSession(delegate: Player): Player {
        return object : ForwardingPlayer(delegate) {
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
                super.pause()
                isForegroundStarted = false
                releaseScreenOffLocks()
                NightbandWidgetProvider.updateAllWidgets(this@RadioPlayerService)
            }

            override fun play() {
                PlaybackPersistence.savePlayingIntent(this@RadioPlayerService, true)
                acquireScreenOffLocks()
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
                        startStreamPlayback(resumeUrl, resumeName, resumeCountry)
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
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        return mediaSession
    }

    @OptIn(UnstableApi::class)
    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        val keepForeground = startInForegroundRequired || PlaybackPersistence.wasPlaying(this)
        isForegroundStarted = keepForeground
        Log.i(
            DIAG_TAG,
            "onUpdateNotification(req=$startInForegroundRequired, keepFg=$keepForeground, items=${activePlayer?.mediaItemCount ?: 0})"
        )
        super.onUpdateNotification(session, keepForeground)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        Log.i(DIAG_TAG, "onStartCommand(action=${intent?.action}, startId=$startId) | ${diagStateSnapshot()}")
        if (intent == null) {
            val last = PlaybackPersistence.loadLastStation(this)
            if (last != null && PlaybackPersistence.wasPlaying(this)) {
                PlaybackStateHolder.updateStation(last)
                val url = last.urlResolved.ifBlank { last.url }
                activeUrl = url
                fallbackUrl = last.url
                activeStationName = last.name
                activeCountry = last.country
                aospFailedForCurrentStation = false
                acquireScreenOffLocks()
                ensureForegroundStarted(last.name)
                startStreamPlayback(url, last.name, last.country)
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
                handlePlayCommand(url, fbUrl, name, country)
            }
            ACTION_PAUSE -> {
                PlaybackPersistence.savePlayingIntent(this, false)
                wasPlayingBeforeNetworkLoss = false
                cancelScheduledReconnect()
                activePlayer?.pause()
                isForegroundStarted = false
                PlaybackStateHolder.updateBufferHealth("Standby (Paused)")
                releaseScreenOffLocks()
                NightbandWidgetProvider.updateAllWidgets(this)
            }
            ACTION_RESUME -> {
                PlaybackPersistence.savePlayingIntent(this, true)
                acquireScreenOffLocks()
                val player = activePlayer
                if (player == null || player.mediaItemCount == 0) {
                    val last = PlaybackPersistence.loadLastStation(this)
                    val resumeUrl = activeUrl ?: last?.let { it.urlResolved.ifBlank { it.url } }
                    val resumeName = if (activeUrl != null) activeStationName else (last?.name ?: activeStationName)
                    val resumeCountry = if (activeUrl != null) activeCountry else (last?.country ?: activeCountry)
                    if (!resumeUrl.isNullOrBlank()) {
                        activeUrl = resumeUrl
                        activeStationName = resumeName
                        activeCountry = resumeCountry
                        ensureForegroundStarted(resumeName)
                        startStreamPlayback(resumeUrl, resumeName, resumeCountry)
                    }
                } else {
                    ensureForegroundStarted(activeStationName)
                    player.prepare()
                    player.play()
                }
            }
            ACTION_SWITCH_ENGINE -> {
                handleSwitchEngineCommand()
            }
            ACTION_STOP -> {
                performExplicitStop()
            }
        }
        return START_STICKY
    }

    private fun handlePlayCommand(
        url: String?,
        fbUrl: String?,
        name: String,
        country: String
    ) {
        if (!url.isNullOrBlank()) {
            activeUrl = url
            fallbackUrl = fbUrl
            activeStationName = name
            activeCountry = country
            triedFallback = false
            aospFailedForCurrentStation = false
            reconnectAttempts = 0
            val mode = PlaybackPersistence.loadAdaptiveMode(this)
            SharedPlayerManager.setAdaptiveConstraints(
                mode = mode,
                degradedConnection = mode == AdaptiveBitrateMode.LOW_BANDWIDTH
            )
            acquireScreenOffLocks()
            ensureForegroundStarted(name)
            startStreamPlayback(url, name, country)
        } else {
            ensureForegroundStarted(activeStationName)
        }
    }

    private fun handleSwitchEngineCommand() {
        aospFailedForCurrentStation = false
        val url = activeUrl ?: PlaybackPersistence.loadLastStation(this)?.let {
            it.urlResolved.ifBlank { it.url }
        }
        if (PlaybackPersistence.wasPlaying(this) && !url.isNullOrBlank()) {
            acquireScreenOffLocks()
            ensureForegroundStarted(activeStationName)
            startStreamPlayback(url, activeStationName, activeCountry)
        } else {
            ensureActiveEngine(shouldUseExoPlayer(url))
        }
    }

    private fun performExplicitStop() {
        PlaybackPersistence.savePlayingIntent(this, false)
        wasPlayingBeforeNetworkLoss = false
        cancelScheduledReconnect()
        activePlayer?.let { p ->
            p.stop()
            p.clearMediaItems()
        }
        releaseScreenOffLocks()
        PlaybackStateHolder.updatePlaying(false)
        PlaybackStateHolder.updateBuffering(false)
        PlaybackStateHolder.updateBufferHealth("Standby")
        NightbandWidgetProvider.updateAllWidgets(this)
        isForegroundStarted = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun publishBufferHealth() {
        val player = activePlayer
        val text = when {
            player == null || !PlaybackPersistence.wasPlaying(this) -> "Standby"
            usingExoPlayer -> "Media3 Exo · ${player.totalBufferedDuration / 1000L}s buffered"
            else -> "AOSP Direct"
        }
        PlaybackStateHolder.updateBufferHealth(text)
    }

    private fun acquireScreenOffLocks() {
        try {
            if (cpuWakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                cpuWakeLock = pm?.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    WAKE_LOCK_TAG
                )?.apply {
                    setReferenceCounted(false)
                }
            }
            if (cpuWakeLock?.isHeld == false) {
                cpuWakeLock?.acquire(12 * 60 * 60 * 1000L)
            }
        } catch (e: Exception) {
            Log.w("RadioPlayerService", "Unable to acquire PartialWakeLock", e)
        }

        try {
            if (wifiLock == null) {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                @Suppress("DEPRECATION")
                val lockMode = WifiManager.WIFI_MODE_FULL_HIGH_PERF
                wifiLock = wm?.createWifiLock(lockMode, WIFI_LOCK_TAG)?.apply {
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
                // Ensure the service is started (not merely bound by MediaController) so unbinding
                // in MainActivity.onStop() on screen-off never destroys the active foreground service.
                startService(Intent(this, RadioPlayerService::class.java))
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
                Log.i(DIAG_TAG, "startForeground OK (station=$stationName)")
            } catch (e: Exception) {
                isForegroundStarted = false
                Log.e(DIAG_TAG, "Unable to start foreground", e)
                PlaybackStateHolder.recordDiagnostic("FGS start failed: ${e.javaClass.simpleName}")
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

    private fun startStreamPlayback(
        url: String,
        name: String,
        country: String,
        forceExoPlayer: Boolean = false
    ) {
        cancelScheduledReconnect()
        hasStartedCurrentStream = false
        PlaybackStateHolder.updateError(null)
        PlaybackStateHolder.updateBuffering(true)

        val useExo = shouldUseExoPlayer(url, forceExoPlayer)
        val player = ensureActiveEngine(useExo)
        if (useExo) {
            SharedPlayerManager.consumeTransferredBytes()
        }

        val mediaItem = buildMediaItem(url, name, country)
        isInternalRestart = true
        try {
            player.apply {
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
                activePlayer?.playbackState == Player.STATE_IDLE
            ) {
                if (isNetworkConnected()) {
                    acquireScreenOffLocks()
                    ensureForegroundStarted(activeStationName)
                    PlaybackStateHolder.recordDiagnostic("IDLE recovery (${engineTag()})")
                    startStreamPlayback(url, activeStationName, activeCountry)
                } else {
                    wasPlayingBeforeNetworkLoss = true
                    Log.w(DIAG_TAG, "IDLE recovery waiting for network | ${diagStateSnapshot()}")
                    scheduleReconnect()
                }
            }
        }
        reconnectRunnable = runnable
        mainHandler.postDelayed(runnable, 1_000L)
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
        Log.w(DIAG_TAG, "scheduleReconnect(attempt=$reconnectAttempts, delayMs=$delayMs) | ${diagStateSnapshot()}")
        PlaybackStateHolder.updateError("Reconnecting stream (attempt $reconnectAttempts)…")
        val runnable = Runnable {
            reconnectRunnable = null
            if (PlaybackPersistence.wasPlaying(this@RadioPlayerService)) {
                if (isNetworkConnected()) {
                    startStreamPlayback(url, activeStationName, activeCountry)
                } else {
                    wasPlayingBeforeNetworkLoss = true
                    PlaybackStateHolder.updateError("Waiting for network — screen-off lock active")
                    // Keep polling even if onAvailable does not fire on an unchanged default network
                    scheduleReconnect()
                }
            }
        }
        reconnectRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs)
    }

    private fun scheduleFocusRegainCheck(attempt: Int) {
        cancelFocusRegainCheck()
        val runnable = Runnable {
            focusRegainRunnable = null
            val player = activePlayer ?: return@Runnable
            if (!PlaybackPersistence.wasPlaying(this@RadioPlayerService) || player.playWhenReady) return@Runnable
            val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            if (am != null && !am.isMusicActive) {
                val url = activeUrl
                if (!url.isNullOrBlank()) {
                    PlaybackStateHolder.recordDiagnostic("Focus regained, resuming (${engineTag()})")
                    acquireScreenOffLocks()
                    ensureForegroundStarted(activeStationName)
                    startStreamPlayback(url, activeStationName, activeCountry)
                    return@Runnable
                }
            }
            if (attempt + 1 < FOCUS_REGAIN_MAX_ATTEMPTS) {
                scheduleFocusRegainCheck(attempt + 1)
            } else {
                PlaybackStateHolder.recordDiagnostic("Focus not regained, staying paused")
                PlaybackPersistence.savePlayingIntent(this@RadioPlayerService, false)
                releaseScreenOffLocks()
            }
        }
        focusRegainRunnable = runnable
        mainHandler.postDelayed(runnable, FOCUS_REGAIN_POLL_MS)
    }

    private fun cancelFocusRegainCheck() {
        focusRegainRunnable?.let { mainHandler.removeCallbacks(it) }
        focusRegainRunnable = null
    }

    private fun cancelScheduledReconnect() {
        cancelFocusRegainCheck()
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

    private fun isBatteryWhitelisted(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        return pm?.isIgnoringBatteryOptimizations(packageName) ?: false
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
            .setContentText("Loading live audio…")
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
                        if (isNetworkConnected()) return@post
                        if (PlaybackPersistence.wasPlaying(this@RadioPlayerService)) {
                            wasPlayingBeforeNetworkLoss = true
                            acquireScreenOffLocks()
                            ensureForegroundStarted(activeStationName)
                            PlaybackStateHolder.recordDiagnostic("Net lost (buffer active)")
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
                                PlaybackStateHolder.recordDiagnostic("Background net blocked")
                            }
                        } else if (wasPlayingBeforeNetworkLoss &&
                            PlaybackPersistence.wasPlaying(this@RadioPlayerService)
                        ) {
                            PlaybackStateHolder.recordDiagnostic("Background net unblocked")
                            resumeAfterNetworkReady()
                        }
                    }
                }

                override fun onAvailable(network: Network) {
                    mainHandler.post {
                        if (wasPlayingBeforeNetworkLoss && PlaybackPersistence.wasPlaying(this@RadioPlayerService)) {
                            PlaybackStateHolder.recordDiagnostic("Net restored")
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
        val player = activePlayer
        if (player == null || !player.isPlaying) {
            val url = activeUrl
            if ((player == null || player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED) &&
                !url.isNullOrBlank()
            ) {
                startStreamPlayback(url, activeStationName, activeCountry)
            } else if (player != null) {
                player.prepare()
                player.play()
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
            ContextCompat.registerReceiver(
                this,
                receiver,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        } catch (e: Exception) {
            Log.w(DIAG_TAG, "Battery receiver registration failed", e)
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
                        val whitelistLabel = if (isBatteryWhitelisted()) "Unrestricted" else "Standard"
                        val bufLabel = if (usingExoPlayer) {
                            "buf=${exoPlayer?.totalBufferedDuration ?: 0L}ms"
                        } else {
                            "aosp=${activePlayer?.isPlaying == true}"
                        }
                        acquireScreenOffLocks()
                        ensureForegroundStarted(activeStationName)
                        Log.i(
                            DIAG_TAG,
                            "ACTION_SCREEN_OFF (whitelist=$whitelistLabel, idle=$idle, saver=$saver) | ${diagStateSnapshot()}"
                        )
                        PlaybackStateHolder.recordDiagnostic(
                            "Screen OFF (${engineTag()}, whitelist=$whitelistLabel, idle=$idle, saver=$saver, $bufLabel)"
                        )
                    }
                    Intent.ACTION_SCREEN_ON -> {
                        acquireScreenOffLocks()
                        Log.i(DIAG_TAG, "ACTION_SCREEN_ON | ${diagStateSnapshot()}")
                        PlaybackStateHolder.recordDiagnostic("Screen ON (${engineTag()})")
                        publishBufferHealth()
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
            ContextCompat.registerReceiver(
                this,
                receiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        } catch (e: Exception) {
            Log.w(DIAG_TAG, "Screen receiver registration failed", e)
        }
    }

    private fun startWidgetTicker() {
        if (widgetTickerJob?.isActive == true) return
        widgetTickerJob = serviceScope.launch {
            while (isActive) {
                delay(30_000L)
                publishBufferHealth()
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
        val stopOnSwipe = player == null || (!player.playWhenReady && !PlaybackPersistence.wasPlaying(this))
        Log.i(DIAG_TAG, "onTaskRemoved(stopOnSwipe=$stopOnSwipe) | ${diagStateSnapshot()}")
        PlaybackStateHolder.recordDiagnostic("Task removed (stop=$stopOnSwipe)")
        if (stopOnSwipe) {
            stopSelf()
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        Log.w(DIAG_TAG, "Service onTrimMemory(level=$level) | ${diagStateSnapshot()}")
        if (PlaybackPersistence.wasPlaying(this)) {
            PlaybackStateHolder.recordDiagnostic("Service trimMemory(lvl=$level)")
        }
    }

    override fun onDestroy() {
        Log.w(DIAG_TAG, "Service onDestroy | ${diagStateSnapshot()}")
        PlaybackStateHolder.recordDiagnostic("Service destroyed")
        cancelScheduledReconnect()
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
        exoPlayer?.removeListener(playerListener)
        aospPlayer?.removeListener(playerListener)
        mediaSession?.release()
        mediaSession = null
        aospPlayer?.release()
        aospPlayer = null
        activePlayer = null
        AudioFxManager.release()
        SharedPlayerManager.releasePlayer()
        exoPlayer = null
        PlaybackStateHolder.updatePlaying(false)
        PlaybackStateHolder.updateBuffering(false)
        PlaybackStateHolder.updateBufferHealth("Standby")
        NightbandWidgetProvider.updateAllWidgets(this)
        super.onDestroy()
    }
}
