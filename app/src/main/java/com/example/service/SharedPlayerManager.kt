package com.example.service

import android.content.Context
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter

/**
 * Owns a single, shared ExoPlayer instance across the application process to guarantee
 * low memory usage on 128MB RAM devices and prevent competing audio decoders.
 */
object SharedPlayerManager {

    @Volatile
    private var sharedPlayer: ExoPlayer? = null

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
            val bandwidthMeter = DefaultBandwidthMeter.Builder(appContext).build()

            // Safe buffer parameters: minBufferMs (6000) >= bufferForPlaybackAfterRebufferMs (3000) >= bufferForPlaybackMs (1500)
            // Target buffer capped at 2MB for strict 128MB RAM budget
            val loadControl = DefaultLoadControl.Builder()
                .setBufferDurationsMs(6_000, 15_000, 1_500, 3_000)
                .setTargetBufferBytes(2 * 1024 * 1024)
                .setPrioritizeTimeOverSizeThresholds(false)
                .build()

            val httpDataSourceFactory = DefaultHttpDataSource.Factory()
                .setUserAgent("NightbandRadio/1.0 (Android; Media3)")
                .setConnectTimeoutMs(12_000)
                .setReadTimeoutMs(15_000)
                .setAllowCrossProtocolRedirects(true)

            val mediaSourceFactory = DefaultMediaSourceFactory(httpDataSourceFactory)

            val player = ExoPlayer.Builder(appContext)
                .setLooper(Looper.getMainLooper())
                .setMediaSourceFactory(mediaSourceFactory)
                .setBandwidthMeter(bandwidthMeter)
                .setLoadControl(loadControl)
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
            return player
        }
    }

    fun getExistingPlayer(): ExoPlayer? = sharedPlayer

    fun releasePlayer() {
        synchronized(this) {
            sharedPlayer?.release()
            sharedPlayer = null
        }
    }
}
