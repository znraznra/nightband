package com.example

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.common.PlaybackException
import com.example.service.LiveRadioDataSource
import com.example.service.RadioLoadErrorHandlingPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.EOFException
import java.io.IOException

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LiveRadioResilienceTest {

    private class FakeHttpDataSource(
        private val fail416OnceOnPositionedOpen: Boolean = false,
        private val chunkBeforeEof: ByteArray? = null
    ) : HttpDataSource {
        val openedPositions = mutableListOf<Long>()
        private var failed416Once = false
        private var servedChunk = false

        override fun addTransferListener(transferListener: TransferListener) = Unit

        override fun open(dataSpec: DataSpec): Long {
            openedPositions += dataSpec.position
            servedChunk = false
            if (fail416OnceOnPositionedOpen && dataSpec.position > 0L && !failed416Once) {
                failed416Once = true
                throw HttpDataSource.InvalidResponseCodeException(
                    416,
                    "Range Not Satisfiable",
                    null,
                    emptyMap(),
                    dataSpec,
                    ByteArray(0)
                )
            }
            return C.LENGTH_UNSET.toLong()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val chunk = chunkBeforeEof
            if (chunk != null && !servedChunk) {
                servedChunk = true
                val toCopy = minOf(length, chunk.size)
                System.arraycopy(chunk, 0, buffer, offset, toCopy)
                return toCopy
            }
            return C.RESULT_END_OF_INPUT
        }

        override fun getUri(): Uri? = null
        override fun getResponseHeaders(): Map<String, List<String>> = emptyMap()
        override fun close() = Unit
        override fun setRequestProperty(name: String, value: String) = Unit
        override fun clearRequestProperty(name: String) = Unit
        override fun clearAllRequestProperties() = Unit
        override fun getResponseCode(): Int = 200
    }

    private fun loadErrorInfo(ex: IOException, errorCount: Int = 1): LoadErrorInfo {
        val spec = DataSpec(Uri.parse("https://radio.example.com/stream.mp3"))
        val loadEvent = LoadEventInfo(0L, spec, 0L)
        val mediaLoad = MediaLoadData(C.DATA_TYPE_MEDIA)
        return LoadErrorInfo(loadEvent, mediaLoad, ex, errorCount)
    }

    @Test
    fun `strips byte offset on live progressive stream retries`() {
        val fakeUpstream = FakeHttpDataSource()
        val liveSource = LiveRadioDataSource(fakeUpstream)

        val retrySpec = DataSpec.Builder()
            .setUri("https://radio.example.com/live.mp3")
            .setPosition(2_400_000L)
            .setLength(C.LENGTH_UNSET.toLong())
            .build()

        liveSource.open(retrySpec)
        assertEquals(listOf(0L), fakeUpstream.openedPositions)
    }

    @Test
    fun `preserves byte range offsets on segmented HLS requests and recovers from 416`() {
        val fakeUpstream = FakeHttpDataSource(fail416OnceOnPositionedOpen = true)
        val liveSource = LiveRadioDataSource(fakeUpstream)

        val hlsSegmentSpec = DataSpec.Builder()
            .setUri("https://radio.example.com/segment01.ts")
            .setPosition(1024L)
            .setLength(C.LENGTH_UNSET.toLong())
            .build()

        liveSource.open(hlsSegmentSpec)
        assertEquals(listOf(1024L, 0L), fakeUpstream.openedPositions)
    }

    @Test
    fun `converts mid-stream EOF on infinite stream into retriable EOFException while leaving segmented EOF intact`() {
        val liveFake = FakeHttpDataSource(chunkBeforeEof = byteArrayOf(1, 2, 3, 4))
        val liveSource = LiveRadioDataSource(liveFake)
        val buf = ByteArray(16)

        liveSource.open(DataSpec(Uri.parse("https://radio.example.com/live.mp3")))
        assertEquals(4, liveSource.read(buf, 0, buf.size))
        var threwEof = false
        try {
            liveSource.read(buf, 0, buf.size)
        } catch (_: EOFException) {
            threwEof = true
        }
        assertTrue(threwEof)

        val segFake = FakeHttpDataSource(chunkBeforeEof = byteArrayOf(1, 2, 3, 4))
        val segSource = LiveRadioDataSource(segFake)
        segSource.open(DataSpec(Uri.parse("https://radio.example.com/seg1.ts")))
        assertEquals(4, segSource.read(buf, 0, buf.size))
        assertEquals(C.RESULT_END_OF_INPUT, segSource.read(buf, 0, buf.size))
    }

    @Test
    fun `retry policy retries PositionOutOfRange and IO exceptions instead of fatal abort`() {
        val policy = RadioLoadErrorHandlingPolicy(isOnline = { true })

        val outOfRange = DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        val retryDelayRange = policy.getRetryDelayMsFor(loadErrorInfo(outOfRange, errorCount = 1))
        assertNotEquals(C.TIME_UNSET, retryDelayRange)
        assertTrue(retryDelayRange > 0L)

        val transientIo = IOException("Connection reset by peer")
        assertEquals(500L, policy.getRetryDelayMsFor(loadErrorInfo(transientIo, errorCount = 1)))
        assertEquals(5_000L, policy.getRetryDelayMsFor(loadErrorInfo(transientIo, errorCount = 6)))

        val fatalParser = ParserException.createForMalformedContainer("bad stream", null)
        assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(loadErrorInfo(fatalParser, errorCount = 1)))
    }
}
