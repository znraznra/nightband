package com.example.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import android.media.AudioAttributes as AndroidAudioAttributes

/**
 * Media3 [SimpleBasePlayer] adapter backed by Android's stock [android.media.MediaPlayer].
 *
 * Unlike ExoPlayer (which runs socket reads, codec buffers, and AudioTrack writes inside the app's
 * own JVM/native threads), [MediaPlayer] delegates HTTP streaming, hardware/software decoding,
 * audio rendering, and kernel wake locks to the system `mediaserver` / `audioserver` daemons,
 * matching stock AOSP music players on OEM devices with aggressive app-process suspension.
 */
@OptIn(UnstableApi::class)
class SystemMediaPlayerAdapter(
    context: Context
) : SimpleBasePlayer(Looper.getMainLooper()) {

    private val appContext: Context = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val media3AudioAttributes = AudioAttributes.Builder()
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
        .setUsage(C.USAGE_MEDIA)
        .build()

    private val androidAudioAttributes = AndroidAudioAttributes.Builder()
        .setUsage(AndroidAudioAttributes.USAGE_MEDIA)
        .setContentType(AndroidAudioAttributes.CONTENT_TYPE_MUSIC)
        .build()

    private var mediaPlayer: MediaPlayer? = null
    private var currentMediaItem: MediaItem? = null
    private var internalPlaybackState: Int = STATE_IDLE
    private var playWhenReadyState: Boolean = false
    private var playWhenReadyReason: Int = PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
    private var suppressionReason: Int = PLAYBACK_SUPPRESSION_REASON_NONE
    private var playerVolume: Float = 1.0f
    private var duckMultiplier: Float = 1.0f
    private var lastError: PlaybackException? = null

    private var hasPrepared: Boolean = false
    private var pausedForTransientLoss: Boolean = false
    private var hasAudioFocus: Boolean = false
    private var focusRequest: AudioFocusRequest? = null
    private var noisyReceiverRegistered: Boolean = false
    private var isReleased: Boolean = false

    var onAudioSessionReady: ((Int) -> Unit)? = null
    var onDiagnosticEvent: ((String) -> Unit)? = null

    private val availableCommands: Player.Commands = Player.Commands.Builder()
        .addAll(
            COMMAND_PLAY_PAUSE,
            COMMAND_PREPARE,
            COMMAND_STOP,
            COMMAND_SET_MEDIA_ITEM,
            COMMAND_CHANGE_MEDIA_ITEMS,
            COMMAND_GET_CURRENT_MEDIA_ITEM,
            COMMAND_GET_TIMELINE,
            COMMAND_GET_METADATA,
            COMMAND_GET_VOLUME,
            COMMAND_SET_VOLUME,
            COMMAND_GET_AUDIO_ATTRIBUTES,
            COMMAND_RELEASE
        )
        .build()

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                mainHandler.post {
                    playWhenReadyState = false
                    playWhenReadyReason = PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY
                    pausedForTransientLoss = false
                    suppressionReason = PLAYBACK_SUPPRESSION_REASON_NONE
                    pauseInternal()
                    abandonAudioFocus()
                    invalidateState()
                }
            }
        }
    }

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        mainHandler.post {
            when (focusChange) {
                AudioManager.AUDIOFOCUS_LOSS -> {
                    hasAudioFocus = false
                    pausedForTransientLoss = false
                    playWhenReadyState = false
                    playWhenReadyReason = PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS
                    suppressionReason = PLAYBACK_SUPPRESSION_REASON_NONE
                    pauseInternal()
                    abandonAudioFocus()
                    invalidateState()
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                    pausedForTransientLoss = true
                    suppressionReason = PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS
                    pauseInternal()
                    invalidateState()
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                    duckMultiplier = 0.25f
                    applyVolume()
                }
                AudioManager.AUDIOFOCUS_GAIN -> {
                    hasAudioFocus = true
                    duckMultiplier = 1.0f
                    applyVolume()
                    if (pausedForTransientLoss) {
                        pausedForTransientLoss = false
                        suppressionReason = PLAYBACK_SUPPRESSION_REASON_NONE
                        if (playWhenReadyState && hasPrepared) {
                            startInternal()
                        }
                        invalidateState()
                    }
                }
            }
        }
    }

    fun currentAudioSessionId(): Int {
        return try {
            mediaPlayer?.audioSessionId ?: C.AUDIO_SESSION_ID_UNSET
        } catch (_: Exception) {
            C.AUDIO_SESSION_ID_UNSET
        }
    }

    override fun getState(): State {
        val item = currentMediaItem
        val effectiveState = when {
            item == null -> STATE_IDLE
            lastError != null -> STATE_IDLE
            else -> internalPlaybackState
        }
        val builder = State.Builder()
            .setAvailableCommands(availableCommands)
            .setPlayWhenReady(playWhenReadyState, playWhenReadyReason)
            .setPlaybackState(effectiveState)
            .setPlaybackSuppressionReason(suppressionReason)
            .setVolume(playerVolume)
            .setAudioAttributes(media3AudioAttributes)
            .setPlayerError(lastError)
            .setIsLoading(item != null && effectiveState == STATE_BUFFERING && lastError == null)

        if (item != null) {
            val uid = item.mediaId.ifBlank {
                item.localConfiguration?.uri?.toString() ?: "nightband_live_stream"
            }
            val itemData = MediaItemData.Builder(uid)
                .setMediaItem(item)
                .setMediaMetadata(item.mediaMetadata)
                .setIsSeekable(false)
                .setIsDynamic(true)
                .build()
            builder.setPlaylist(listOf(itemData))
            builder.setCurrentMediaItemIndex(0)
        } else {
            builder.setPlaylist(emptyList())
            builder.setCurrentMediaItemIndex(C.INDEX_UNSET)
        }

        return builder.build()
    }

    override fun handleSetMediaItems(
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long
    ): ListenableFuture<*> {
        currentMediaItem = mediaItems.firstOrNull()
        lastError = null
        hasPrepared = false
        internalPlaybackState = STATE_IDLE
        LocalStreamProxy.stop()
        releaseMediaPlayerOnly()
        invalidateState()
        return Futures.immediateVoidFuture()
    }

    override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int): ListenableFuture<*> {
        if (fromIndex <= 0 && toIndex >= 1) {
            currentMediaItem = null
            lastError = null
            hasPrepared = false
            internalPlaybackState = STATE_IDLE
            LocalStreamProxy.stop()
            releaseMediaPlayerOnly()
            abandonAudioFocus()
            unregisterNoisyReceiver()
            invalidateState()
        }
        return Futures.immediateVoidFuture()
    }

    override fun handlePrepare(): ListenableFuture<*> {
        if (isReleased) return Futures.immediateVoidFuture()
        val item = currentMediaItem ?: return Futures.immediateVoidFuture()
        val uri = item.localConfiguration?.uri ?: return Futures.immediateVoidFuture()

        lastError = null
        hasPrepared = false
        internalPlaybackState = STATE_BUFFERING
        LocalStreamProxy.stop()
        releaseMediaPlayerOnly()

        try {
            val rawUriString = uri.toString()
            val shouldProxy = (rawUriString.startsWith("http://", ignoreCase = true) ||
                rawUriString.startsWith("https://", ignoreCase = true)) &&
                !rawUriString.contains(".m3u8", ignoreCase = true)

            val targetUri: Uri = if (shouldProxy) {
                Uri.parse(
                    LocalStreamProxy.start(
                        remoteUrl = rawUriString,
                        client = SharedPlayerManager.getStreamOkHttpClient()
                    )
                )
            } else {
                uri
            }

            val mp = MediaPlayer().apply {
                setWakeMode(appContext, PowerManager.PARTIAL_WAKE_LOCK)
                setAudioAttributes(androidAudioAttributes)
                val v = (playerVolume * duckMultiplier).coerceIn(0f, 1f)
                setVolume(v, v)

                setOnPreparedListener { readyPlayer ->
                    if (isReleased || mediaPlayer !== readyPlayer) return@setOnPreparedListener
                    hasPrepared = true
                    internalPlaybackState = STATE_READY
                    val sid = try {
                        readyPlayer.audioSessionId
                    } catch (_: Exception) {
                        C.AUDIO_SESSION_ID_UNSET
                    }
                    if (sid > 0) {
                        onAudioSessionReady?.invoke(sid)
                    }
                    if (playWhenReadyState && suppressionReason == PLAYBACK_SUPPRESSION_REASON_NONE) {
                        if (requestAudioFocus()) {
                            startInternal()
                        } else {
                            playWhenReadyState = false
                            playWhenReadyReason = PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS
                        }
                    }
                    invalidateState()
                }

                setOnInfoListener { mpInstance, what, _ ->
                    if (isReleased || mediaPlayer !== mpInstance) return@setOnInfoListener false
                    when (what) {
                        MediaPlayer.MEDIA_INFO_BUFFERING_START -> {
                            internalPlaybackState = STATE_BUFFERING
                            invalidateState()
                            true
                        }
                        MediaPlayer.MEDIA_INFO_BUFFERING_END -> {
                            if (hasPrepared) {
                                internalPlaybackState = STATE_READY
                                invalidateState()
                            }
                            true
                        }
                        MediaPlayer.MEDIA_INFO_AUDIO_NOT_PLAYING -> {
                            onDiagnosticEvent?.invoke("AOSP audio track stalled")
                            false
                        }
                        else -> false
                    }
                }

                setOnCompletionListener { mpInstance ->
                    if (isReleased || mediaPlayer !== mpInstance) return@setOnCompletionListener
                    hasPrepared = false
                    internalPlaybackState = STATE_ENDED
                    LocalStreamProxy.stop()
                    unregisterNoisyReceiver()
                    invalidateState()
                }

                setOnErrorListener { mpInstance, what, extra ->
                    if (isReleased || mediaPlayer !== mpInstance) return@setOnErrorListener true
                    Log.w("SystemMediaPlayer", "MediaPlayer error what=$what extra=$extra for $uri")
                    hasPrepared = false
                    LocalStreamProxy.stop()
                    releaseMediaPlayerOnly()
                    unregisterNoisyReceiver()
                    internalPlaybackState = STATE_IDLE
                    lastError = PlaybackException(
                        "AOSP MediaPlayer error ($what/$extra)",
                        null,
                        PlaybackException.ERROR_CODE_IO_UNSPECIFIED
                    )
                    invalidateState()
                    true
                }
            }

            mediaPlayer = mp
            val headers = mapOf("User-Agent" to "NightbandRadio/1.0 (Android; AOSP MediaPlayer)")
            try {
                mp.setDataSource(appContext, targetUri, headers)
            } catch (_: Exception) {
                mp.setDataSource(targetUri.toString())
            }
            mp.prepareAsync()
        } catch (e: Exception) {
            Log.e("SystemMediaPlayer", "Failed to prepare AOSP MediaPlayer", e)
            hasPrepared = false
            LocalStreamProxy.stop()
            releaseMediaPlayerOnly()
            internalPlaybackState = STATE_IDLE
            lastError = PlaybackException(
                e.message ?: "Failed to open stream",
                e,
                PlaybackException.ERROR_CODE_IO_UNSPECIFIED
            )
        }

        invalidateState()
        return Futures.immediateVoidFuture()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        if (isReleased) return Futures.immediateVoidFuture()
        playWhenReadyState = playWhenReady
        playWhenReadyReason = PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST

        if (playWhenReady) {
            pausedForTransientLoss = false
            suppressionReason = PLAYBACK_SUPPRESSION_REASON_NONE
            if (requestAudioFocus()) {
                if (hasPrepared) {
                    startInternal()
                }
            } else {
                playWhenReadyState = false
                playWhenReadyReason = PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS
            }
        } else {
            pausedForTransientLoss = false
            suppressionReason = PLAYBACK_SUPPRESSION_REASON_NONE
            pauseInternal()
            abandonAudioFocus()
        }
        invalidateState()
        return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> {
        playWhenReadyState = false
        pausedForTransientLoss = false
        suppressionReason = PLAYBACK_SUPPRESSION_REASON_NONE
        hasPrepared = false
        internalPlaybackState = STATE_IDLE
        LocalStreamProxy.stop()
        releaseMediaPlayerOnly()
        abandonAudioFocus()
        unregisterNoisyReceiver()
        invalidateState()
        return Futures.immediateVoidFuture()
    }

    override fun handleSetVolume(volume: Float): ListenableFuture<*> {
        playerVolume = volume.coerceIn(0f, 1f)
        applyVolume()
        invalidateState()
        return Futures.immediateVoidFuture()
    }

    override fun handleRelease(): ListenableFuture<*> {
        isReleased = true
        playWhenReadyState = false
        hasPrepared = false
        internalPlaybackState = STATE_IDLE
        LocalStreamProxy.stop()
        releaseMediaPlayerOnly()
        abandonAudioFocus()
        unregisterNoisyReceiver()
        currentMediaItem = null
        return Futures.immediateVoidFuture()
    }

    private fun startInternal() {
        val mp = mediaPlayer ?: return
        if (!hasPrepared) return
        try {
            if (!mp.isPlaying) {
                mp.start()
            }
            registerNoisyReceiver()
        } catch (e: Exception) {
            Log.w("SystemMediaPlayer", "Failed to start MediaPlayer", e)
        }
    }

    private fun pauseInternal() {
        val mp = mediaPlayer ?: return
        try {
            if (hasPrepared && mp.isPlaying) {
                mp.pause()
            }
        } catch (_: Exception) {
        }
        unregisterNoisyReceiver()
    }

    private fun applyVolume() {
        val mp = mediaPlayer ?: return
        val v = (playerVolume * duckMultiplier).coerceIn(0f, 1f)
        try {
            mp.setVolume(v, v)
        } catch (_: Exception) {
        }
    }

    private fun requestAudioFocus(): Boolean {
        if (hasAudioFocus) return true
        val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(androidAudioAttributes)
                .setAcceptsDelayedFocusGain(false)
                .setWillPauseWhenDucked(false)
                .setOnAudioFocusChangeListener(focusChangeListener, mainHandler)
                .build()
                .also { focusRequest = it }
            audioManager.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                focusChangeListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN
            )
        }
        hasAudioFocus = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        return hasAudioFocus
    }

    private fun abandonAudioFocus() {
        if (!hasAudioFocus) return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
            } else {
                @Suppress("DEPRECATION")
                audioManager.abandonAudioFocus(focusChangeListener)
            }
        } catch (_: Exception) {
        }
        hasAudioFocus = false
    }

    private fun registerNoisyReceiver() {
        if (noisyReceiverRegistered) return
        try {
            ContextCompat.registerReceiver(
                appContext,
                noisyReceiver,
                IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            noisyReceiverRegistered = true
        } catch (_: Exception) {
        }
    }

    private fun unregisterNoisyReceiver() {
        if (!noisyReceiverRegistered) return
        try {
            appContext.unregisterReceiver(noisyReceiver)
        } catch (_: Exception) {
        }
        noisyReceiverRegistered = false
    }

    private fun releaseMediaPlayerOnly() {
        val mp = mediaPlayer ?: return
        mediaPlayer = null
        try {
            mp.setOnPreparedListener(null)
            mp.setOnInfoListener(null)
            mp.setOnErrorListener(null)
            mp.setOnCompletionListener(null)
            mp.reset()
        } catch (_: Exception) {
        }
        try {
            mp.release()
        } catch (_: Exception) {
        }
    }
}
