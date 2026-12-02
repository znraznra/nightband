package com.example

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.TrackGroupArray
import com.example.service.SharedPlayerManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(UnstableApi::class)
class PreloadCushionLoadControlTest {

    private fun buildLoadControl(nowMsProvider: () -> Long): SharedPlayerManager.PreloadCushionLoadControl {
        val base = DefaultLoadControl.Builder()
            .setBufferDurationsMs(25_000, 60_000, 1_500, 1_500)
            .setTargetBufferBytes(4 * 1024 * 1024)
            .setPrioritizeTimeOverSizeThresholds(true)
            .setBackBuffer(5_000, false)
            .build()
        return SharedPlayerManager.PreloadCushionLoadControl(base, nowMsProvider)
    }

    private fun params(
        bufferedDurationUs: Long,
        rebuffering: Boolean = false
    ): LoadControl.Parameters {
        return LoadControl.Parameters(
            PlayerId.UNSET,
            Timeline.EMPTY,
            LoadControl.EMPTY_MEDIA_PERIOD_ID,
            0L,
            bufferedDurationUs,
            1.0f,
            true,
            rebuffering,
            C.TIME_UNSET
        )
    }

    @Test
    fun `forwards all LoadControl lifecycle methods without IllegalStateException`() {
        val loadControl = buildLoadControl { 1_000L }

        assertNotNull(loadControl.allocator)
        assertEquals(5_000_000L, loadControl.getBackBufferDurationUs(PlayerId.UNSET))
        assertFalse(loadControl.retainBackBufferFromKeyframe(PlayerId.UNSET))

        loadControl.onPrepared(PlayerId.UNSET)
        loadControl.onTracksSelected(params(0L), TrackGroupArray.EMPTY, emptyArray())

        assertTrue(loadControl.shouldContinueLoading(params(2_000_000L)))
        assertFalse(loadControl.shouldContinuePreloading(Timeline.EMPTY, LoadControl.EMPTY_MEDIA_PERIOD_ID, 2_000_000L))

        loadControl.onStopped(PlayerId.UNSET)
        loadControl.onReleased(PlayerId.UNSET)
    }

    @Test
    fun `holds initial playback until 12s cushion is buffered`() {
        var nowMs = 1_000L
        val loadControl = buildLoadControl { nowMs }
        loadControl.onPrepared(PlayerId.UNSET)
        loadControl.resetPreloadWindow(isHls = false)

        assertFalse(loadControl.shouldStartPlayback(params(1_000_000L)))
        assertFalse(loadControl.shouldStartPlayback(params(2_000_000L)))
        nowMs = 2_000L
        assertFalse(loadControl.shouldStartPlayback(params(8_000_000L)))
        nowMs = 3_000L
        assertTrue(loadControl.shouldStartPlayback(params(12_000_000L)))
    }

    @Test
    fun `releases early on plateau only for HLS streams`() {
        var nowMs = 1_000L
        val loadControl = buildLoadControl { nowMs }
        loadControl.onPrepared(PlayerId.UNSET)

        // Progressive Icecast: 2.5s stall at 6s must NOT trigger early plateau release
        loadControl.resetPreloadWindow(isHls = false)
        assertFalse(loadControl.shouldStartPlayback(params(6_000_000L)))
        nowMs = 3_600L
        assertFalse(loadControl.shouldStartPlayback(params(6_000_000L)))

        // HLS playlist: 2.5s plateau >= 3.5s releases cleanly
        loadControl.resetPreloadWindow(isHls = true)
        assertFalse(loadControl.shouldStartPlayback(params(6_000_000L)))
        nowMs += 2_600L
        assertTrue(loadControl.shouldStartPlayback(params(6_000_000L)))
    }

    @Test
    fun `requires 10s cushion on rebuffer and honors wall-clock timeouts`() {
        var nowMs = 1_000L
        val loadControl = buildLoadControl { nowMs }
        loadControl.onPrepared(PlayerId.UNSET)
        loadControl.resetPreloadWindow(isHls = false)

        assertFalse(loadControl.shouldStartPlayback(params(6_000_000L, rebuffering = true)))
        nowMs += 3_000L
        assertFalse(loadControl.shouldStartPlayback(params(8_000_000L, rebuffering = true)))
        assertTrue(loadControl.shouldStartPlayback(params(10_000_000L, rebuffering = true)))

        loadControl.resetPreloadWindow(isHls = false)
        assertFalse(loadControl.shouldStartPlayback(params(2_000_000L, rebuffering = false)))
        nowMs += 14_100L
        assertTrue(loadControl.shouldStartPlayback(params(2_000_000L, rebuffering = false)))
    }
}
