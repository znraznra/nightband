package com.example.service

import android.content.Context
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLivePlaybackSpeedControl
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter

/**
 * Owns a single, shared ExoPlayer instance across the application process to guarantee
 * low memory usage on 128MB RAM devices, prevent competing audio decoders, and support
 * adaptive bitrate (ABR) track selection on HLS/DASH streams.
 */
object SharedPlayerManager {

    @Volatile
    private var sharedPlayer: ExoPlayer? = null

    @Volatile
    private var trackSelector: DefaultTrackSelector? = null

    @Volatile
    private var bandwidthMeter: DefaultBandwidthMeter? = null

    @Volatile
    private var currentMode: AdaptiveBitrateMode = AdaptiveBitrateMode.AUTO

    @Volatile
    private var degradedModeActive: Boolean = false

    @Volatile
    private var audioEffectsActive: Boolean = false

    @OptIn(UnstableApi::class)
    fun getOrCreatePlayer(context: Context): ExoPlayer {
        val existing = sharedPlayer
        if (existing != null) {
            return existing
        }

        synchronized(this) {
            val doubleCheck = sharedPlayer
            if (doubleCheck != null) {
                return doubleCheck
            }

            val appContext = context.applicationContext
            currentMode = PlaybackPersistence.loadAdaptiveMode(appContext)

            val meter = DefaultBandwidthMeter.Builder(appContext)
                .setResetOnNetworkTypeChange(true)
                .build()
            bandwidthMeter = meter

            val selector = DefaultTrackSelector(
                appContext,
                AdaptiveTrackSelection.Factory()
            )
            trackSelector = selector

            // Keep socket reads active every few seconds (12-18s buffer within 3MB RAM cap) so Wi-Fi/NAT
            // doesn't go idle, and fail fast at 10s on half-open sockets before the buffer runs dry.
            val loadControl = DefaultLoadControl.Builder()
                .setBufferDurationsMs(12_000, 18_000, 1_500, 3_500)
                .setTargetBufferBytes(3 * 1024 * 1024)
                .setPrioritizeTimeOverSizeThresholds(false)
                .build()

            val httpDataSourceFactory = DefaultHttpDataSource.Factory()
                .setUserAgent("NightbandRadio/1.0 (Android; Media3)")
                .setConnectTimeoutMs(10_000)
                .setReadTimeoutMs(10_000)
                .setAllowCrossProtocolRedirects(true)

            val mediaSourceFactory = DefaultMediaSourceFactory(httpDataSourceFactory)
                .setLiveTargetOffsetMs(4_000L)

            val liveSpeedControl = DefaultLivePlaybackSpeedControl.Builder()
                .setFallbackMinPlaybackSpeed(0.98f)
                .setFallbackMaxPlaybackSpeed(1.02f)
                .build()

            val player = ExoPlayer.Builder(appContext)
                .setLooper(Looper.getMainLooper())
                .setTrackSelector(selector)
                .setMediaSourceFactory(mediaSourceFactory)
                .setBandwidthMeter(meter)
                .setLoadControl(loadControl)
                .setLivePlaybackSpeedControl(liveSpeedControl)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                        .setUsage(C.USAGE_MEDIA)
                        .build(),
                    /* handleAudioFocus = */ true
                )
                .setHandleAudioBecomingNoisy(true)
                .setWakeMode(C.WAKE_MODE_NETWORK)
                .build()

            sharedPlayer = player
            applyTrackParameters()
            return player
        }
    }

    fun setAdaptiveConstraints(mode: AdaptiveBitrateMode, degradedConnection: Boolean = false) {
        currentMode = mode
        degradedModeActive = degradedConnection
        applyTrackParameters()
    }

    fun setAudioEffectsActive(active: Boolean) {
        audioEffectsActive = active
        applyTrackParameters()
    }

    @OptIn(UnstableApi::class)
    fun getEstimatedBitrateKbps(): Int {
        val bps = bandwidthMeter?.bitrateEstimate ?: return 0
        return if (bps > 0) (bps / 1000L).toInt() else 0
    }

    @OptIn(UnstableApi::class)
    private fun applyTrackParameters() {
        val player = sharedPlayer ?: return
        val maxAudioBps = when {
            currentMode == AdaptiveBitrateMode.LOW_BANDWIDTH -> 32_000
            currentMode == AdaptiveBitrateMode.AUTO && degradedModeActive -> 40_000
            else -> Int.MAX_VALUE
        }
        // Keep hardware audio offload disabled for continuous live internet radio streams:
        // hardware offload suspends the app loop while draining the DSP buffer, which causes
        // infinite chunked Icecast/MP3 streams to cut off a few minutes after screen-off on many devices.
        val offloadPrefs = AudioOffloadPreferences.Builder()
            .setAudioOffloadMode(AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED)
            .build()

        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setMaxAudioBitrate(maxAudioBps)
            .setAudioOffloadPreferences(offloadPrefs)
            .build()
    }

    fun getExistingPlayer(): ExoPlayer? = sharedPlayer

    fun releasePlayer() {
        synchronized(this) {
            sharedPlayer?.release()
            sharedPlayer = null
            trackSelector = null
            bandwidthMeter = null
        }
    }
}
