package com.example.service

import android.content.Context
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLivePlaybackSpeedControl
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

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

    @Volatile
    private var streamOkHttpClient: OkHttpClient? = null

    private val streamBytesTransferred = AtomicLong(0L)

    @OptIn(UnstableApi::class)
    private val transferTelemetryListener = object : TransferListener {
        override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
        override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
        override fun onBytesTransferred(
            source: DataSource,
            dataSpec: DataSpec,
            isNetwork: Boolean,
            bytesTransferred: Int
        ) {
            if (isNetwork && bytesTransferred > 0) {
                streamBytesTransferred.addAndGet(bytesTransferred.toLong())
            }
        }
        override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
    }

    fun getStreamOkHttpClient(): OkHttpClient {
        val existing = streamOkHttpClient
        if (existing != null) return existing
        synchronized(this) {
            val doubleCheck = streamOkHttpClient
            if (doubleCheck != null) return doubleCheck
            return OkHttpClient.Builder()
                .connectTimeout(12, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .pingInterval(15, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .followRedirects(true)
                .followSslRedirects(true)
                .connectionPool(ConnectionPool(2, 2, TimeUnit.MINUTES))
                .build()
                .also { streamOkHttpClient = it }
        }
    }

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
            streamBytesTransferred.set(0L)

            val meter = DefaultBandwidthMeter.Builder(appContext)
                .setResetOnNetworkTypeChange(true)
                .build()
            bandwidthMeter = meter

            val selector = DefaultTrackSelector(
                appContext,
                AdaptiveTrackSelection.Factory()
            )
            trackSelector = selector

            // 25s-60s buffer capped at 4MB RAM with 2.5s initial fill and 5.0s rebuffer recovery
            // so real-time Icecast/AAC/HLS streams survive screen-off packet bursts without stutter loops.
            val loadControl = DefaultLoadControl.Builder()
                .setBufferDurationsMs(25_000, 60_000, 2_500, 5_000)
                .setTargetBufferBytes(4 * 1024 * 1024)
                .setPrioritizeTimeOverSizeThresholds(false)
                .setBackBuffer(5_000, false)
                .build()

            val httpClient = getStreamOkHttpClient()

            val httpDataSourceFactory = OkHttpDataSource.Factory(httpClient)
                .setUserAgent("NightbandRadio/1.0 (Android; Media3; OkHttp)")
                .setTransferListener(transferTelemetryListener)

            val mediaSourceFactory = DefaultMediaSourceFactory(httpDataSourceFactory)

            // Disable live-edge speed-ups (1.0f min/max) so ExoPlayer plays at natural rate
            // instead of burning through its own forward buffer cushion while the screen is off.
            val liveSpeedControl = DefaultLivePlaybackSpeedControl.Builder()
                .setFallbackMinPlaybackSpeed(1.0f)
                .setFallbackMaxPlaybackSpeed(1.0f)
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

    fun consumeTransferredBytes(): Long = streamBytesTransferred.getAndSet(0L)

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
            streamBytesTransferred.set(0L)
        }
    }
}
