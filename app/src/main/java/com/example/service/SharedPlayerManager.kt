package com.example.service

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.DefaultLivePlaybackSpeedControl
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import java.util.concurrent.atomic.AtomicLong

/**
 * Owns a single, shared ExoPlayer instance across the application process using a lean,
 * Transistor-style Media3 stack (`DefaultHttpDataSource` + `DefaultLoadControl` +
 * `WAKE_MODE_NETWORK`) tuned for 128 MB RAM devices and overnight screen-off resilience.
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
    var onStreamDiagnostic: ((String) -> Unit)? = null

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

    @OptIn(UnstableApi::class)
    private fun createAudioBufferedRenderersFactory(appContext: Context): DefaultRenderersFactory {
        return object : DefaultRenderersFactory(appContext) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioOutputPlaybackParams: Boolean
            ): AudioSink {
                // Keep a 500ms-1000ms AudioTrack PCM buffer to absorb minor screen-off scheduling
                // jitter without exceeding AudioFlinger HAL mixer limits.
                val bufferSizeProvider = DefaultAudioTrackBufferSizeProvider.Builder()
                    .setMinPcmBufferDurationUs(500_000)
                    .setMaxPcmBufferDurationUs(1_000_000)
                    .setPcmBufferMultiplicationFactor(4)
                    .build()

                return DefaultAudioSink.Builder(context)
                    .setAudioTrackBufferSizeProvider(bufferSizeProvider)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioOutputPlaybackParams)
                    .build()
            }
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

            // Clean Transistor-style live audio buffer within 4 MB RAM ceiling:
            // quick 2.5s initial start, 5s rebuffer resume, 15s-50s steady cushion, 0ms back-buffer.
            val loadControl = DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                    /* minBufferMs = */ 15_000,
                    /* maxBufferMs = */ 50_000,
                    /* bufferForPlaybackMs = */ 2_500,
                    /* bufferForPlaybackAfterRebufferMs = */ 5_000
                )
                .setTargetBufferBytes(4 * 1024 * 1024)
                .setPrioritizeTimeOverSizeThresholds(true)
                .setBackBuffer(0, false)
                .build()

            val httpDataSourceFactory = DefaultHttpDataSource.Factory()
                .setUserAgent("NightbandRadio/1.0 (Android; Media3)")
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(10_000)
                .setReadTimeoutMs(10_000)

            val liveDataSourceFactory = LiveRadioDataSource.Factory(
                upstreamFactory = httpDataSourceFactory,
                transferListener = transferTelemetryListener,
                onDiagnostic = { msg -> onStreamDiagnostic?.invoke(msg) }
            )

            val mediaSourceFactory = DefaultMediaSourceFactory(liveDataSourceFactory)
                .setLoadErrorHandlingPolicy(
                    RadioLoadErrorHandlingPolicy(
                        isOnline = { hasNetwork(appContext) },
                        onDiagnostic = { msg -> onStreamDiagnostic?.invoke(msg) }
                    )
                )

            // Disable live-edge speed-ups (1.0f min/max) so ExoPlayer plays at natural rate
            // instead of burning through its own forward buffer cushion while the screen is off.
            val liveSpeedControl = DefaultLivePlaybackSpeedControl.Builder()
                .setFallbackMinPlaybackSpeed(1.0f)
                .setFallbackMaxPlaybackSpeed(1.0f)
                .build()

            val renderersFactory = createAudioBufferedRenderersFactory(appContext)

            val player = ExoPlayer.Builder(appContext, renderersFactory)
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

    private fun hasNetwork(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return true
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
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
