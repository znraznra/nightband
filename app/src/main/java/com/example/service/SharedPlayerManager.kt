package com.example.service

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLivePlaybackSpeedControl
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.net.SocketFactory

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

    @Volatile
    private var preloadLoadControl: PreloadCushionLoadControl? = null

    @Volatile
    var onStreamDiagnostic: ((String) -> Unit)? = null

    private val streamBytesTransferred = AtomicLong(0L)
    private val streamThreadCounter = AtomicInteger(0)

    /**
     * Wraps [DefaultLoadControl] to silently preload up to a 12-second forward cushion
     * before starting initial playback (and 10 seconds after any mid-stream rebuffer),
     * while allowing early start only when a live HLS playlist plateaus below 12 seconds
     * or any stream hits the wall-clock preload cap.
     *
     * Note: Media3's [LoadControl] declares most lifecycle methods as Java `default` methods
     * (throwing IllegalStateException if unimplemented), so every active method MUST be
     * explicitly forwarded rather than relying on Kotlin's `by delegate`.
     */
    @OptIn(UnstableApi::class)
    internal class PreloadCushionLoadControl(
        private val delegate: DefaultLoadControl,
        private val clockMs: () -> Long = { SystemClock.elapsedRealtime() }
    ) : LoadControl {

        private var waitStartMs: Long = 0L
        private var lastGrowthMs: Long = 0L
        private var peakBufferedUs: Long = 0L
        private var isHlsStream: Boolean = false

        @Synchronized
        fun resetPreloadWindow(isHls: Boolean = isHlsStream) {
            isHlsStream = isHls
            waitStartMs = 0L
            lastGrowthMs = 0L
            peakBufferedUs = 0L
        }

        override fun onPrepared(playerId: PlayerId) {
            delegate.onPrepared(playerId)
        }

        override fun onTracksSelected(
            parameters: LoadControl.Parameters,
            trackGroups: TrackGroupArray,
            trackSelections: Array<ExoTrackSelection>
        ) {
            delegate.onTracksSelected(parameters, trackGroups, trackSelections)
        }

        override fun onStopped(playerId: PlayerId) {
            delegate.onStopped(playerId)
        }

        override fun onReleased(playerId: PlayerId) {
            delegate.onReleased(playerId)
        }

        override fun getAllocator(): Allocator = delegate.allocator

        override fun getBackBufferDurationUs(playerId: PlayerId): Long =
            delegate.getBackBufferDurationUs(playerId)

        override fun retainBackBufferFromKeyframe(playerId: PlayerId): Boolean =
            delegate.retainBackBufferFromKeyframe(playerId)

        override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean =
            delegate.shouldContinueLoading(parameters)

        override fun shouldContinuePreloading(
            timeline: Timeline,
            mediaPeriodId: MediaSource.MediaPeriodId,
            bufferedDurationUs: Long
        ): Boolean = delegate.shouldContinuePreloading(timeline, mediaPeriodId, bufferedDurationUs)

        @Synchronized
        override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean {
            if (!delegate.shouldStartPlayback(parameters)) {
                return false
            }

            val nowMs = clockMs()
            val bufferedUs = parameters.bufferedDurationUs
            val targetUs = if (parameters.rebuffering) 10_000_000L else 12_000_000L
            val maxWaitMs = if (parameters.rebuffering) 12_000L else 14_000L
            val plateauMs = 2_500L
            val plateauFloorUs = 3_500_000L

            if (bufferedUs >= targetUs) {
                resetPreloadWindow()
                return true
            }

            if (waitStartMs == 0L) {
                waitStartMs = nowMs
                lastGrowthMs = nowMs
                peakBufferedUs = bufferedUs
                return false
            }

            if (bufferedUs >= peakBufferedUs + 250_000L) {
                peakBufferedUs = bufferedUs
                lastGrowthMs = nowMs
            }

            val timedOut = (nowMs - waitStartMs) >= maxWaitMs
            val plateaued = isHlsStream &&
                bufferedUs >= plateauFloorUs &&
                (nowMs - lastGrowthMs) >= plateauMs

            if (timedOut || plateaued) {
                resetPreloadWindow()
                return true
            }
            return false
        }
    }

    fun resetPreloadWindow(isHls: Boolean = false) {
        preloadLoadControl?.resetPreloadWindow(isHls)
    }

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

    /**
     * Configures TCP_NODELAY and a 64 KB receive window on streaming sockets so bursts
     * arriving after screen-off radio wake-ups can be drained quickly without stall loops.
     */
    private class StreamSocketFactory : SocketFactory() {
        private val delegate = getDefault()

        private fun tune(socket: Socket): Socket {
            try {
                socket.tcpNoDelay = true
                if (socket.receiveBufferSize < 64 * 1024) {
                    socket.receiveBufferSize = 64 * 1024
                }
            } catch (_: Exception) {
            }
            return socket
        }

        override fun createSocket(): Socket = tune(delegate.createSocket())

        override fun createSocket(host: String?, port: Int): Socket =
            tune(delegate.createSocket(host, port))

        override fun createSocket(
            host: String?,
            port: Int,
            localHost: InetAddress?,
            localPort: Int
        ): Socket = tune(delegate.createSocket(host, port, localHost, localPort))

        override fun createSocket(host: InetAddress?, port: Int): Socket =
            tune(delegate.createSocket(host, port))

        override fun createSocket(
            address: InetAddress?,
            port: Int,
            localAddress: InetAddress?,
            localPort: Int
        ): Socket = tune(delegate.createSocket(address, port, localAddress, localPort))
    }

    fun getStreamOkHttpClient(): OkHttpClient {
        val existing = streamOkHttpClient
        if (existing != null) return existing
        synchronized(this) {
            val doubleCheck = streamOkHttpClient
            if (doubleCheck != null) return doubleCheck
            val streamExecutor = Executors.newCachedThreadPool { runnable ->
                Thread(
                    {
                        try {
                            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                        } catch (_: Exception) {
                        }
                        runnable.run()
                    },
                    "NightbandOkHttp-${streamThreadCounter.incrementAndGet()}"
                ).apply {
                    priority = (Thread.MAX_PRIORITY - 1).coerceIn(Thread.MIN_PRIORITY, Thread.MAX_PRIORITY)
                    isDaemon = true
                }
            }
            return OkHttpClient.Builder()
                .dispatcher(Dispatcher(streamExecutor))
                .socketFactory(StreamSocketFactory())
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(12, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .followRedirects(true)
                .followSslRedirects(true)
                .connectionPool(ConnectionPool(2, 2, TimeUnit.MINUTES))
                .build()
                .also { streamOkHttpClient = it }
        }
    }

    @OptIn(UnstableApi::class)
    private fun createAudioBufferedRenderersFactory(appContext: Context): DefaultRenderersFactory {
        return object : DefaultRenderersFactory(appContext) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioOutputPlaybackParams: Boolean
            ): AudioSink {
                // Keep a 500ms-1000ms AudioTrack PCM buffer (2x Media3 default) to absorb minor
                // screen-off scheduling jitter without exceeding AudioFlinger HAL mixer limits.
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

            // 25s-60s buffer capped at 4MB RAM; PreloadCushionLoadControl holds initial playback
            // silently until up to 12s is banked (with plateau/timeout guards for short HLS windows).
            val baseLoadControl = DefaultLoadControl.Builder()
                .setBufferDurationsMs(25_000, 60_000, 1_500, 1_500)
                .setTargetBufferBytes(4 * 1024 * 1024)
                .setPrioritizeTimeOverSizeThresholds(true)
                .setBackBuffer(5_000, false)
                .build()
            val loadControl = PreloadCushionLoadControl(baseLoadControl).also {
                preloadLoadControl = it
            }

            val httpClient = getStreamOkHttpClient()

            // Feed pure, untouched network bytes straight from OkHttpDataSource to ExoPlayer's
            // extractors and decoders (no mid-stream socket splicing into an active decoder).
            val okHttpDataSourceFactory = OkHttpDataSource.Factory(httpClient)
                .setUserAgent("NightbandRadio/1.0 (Android; Media3; OkHttp)")
                .setTransferListener(transferTelemetryListener)

            val mediaSourceFactory = DefaultMediaSourceFactory(okHttpDataSourceFactory)
                .setLoadErrorHandlingPolicy(
                    RadioLoadErrorHandlingPolicy(
                        resilient = PlaybackPersistence.isResilientBetaEnabled(appContext),
                        isOnline = { hasNetwork(appContext) }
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
            preloadLoadControl = null
            streamBytesTransferred.set(0L)
        }
    }
}
