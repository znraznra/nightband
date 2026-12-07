package com.example.service

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.Loader
import java.io.FileNotFoundException
import java.io.IOException
import java.util.Locale

private const val MAX_LOAD_RETRIES = 60

/**
 * Load error policy for live internet radio: keeps retrying transient network drops in place
 * instead of aborting playback into IDLE/ERROR, and avoids treating live byte-offset resets
 * (e.g. HTTP 416 / PositionOutOfRange) as fatal errors.
 */
@OptIn(UnstableApi::class)
internal class RadioLoadErrorHandlingPolicy(
    private val isOnline: () -> Boolean = { true }
) : DefaultLoadErrorHandlingPolicy(MAX_LOAD_RETRIES) {

    override fun getMinimumLoadableRetryCount(dataType: Int): Int = MAX_LOAD_RETRIES

    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val ex = loadErrorInfo.exception
        if (ex is ParserException ||
            ex is FileNotFoundException ||
            ex is HttpDataSource.CleartextNotPermittedException ||
            ex is Loader.UnexpectedLoaderException
        ) {
            return C.TIME_UNSET
        }
        if (ex is HttpDataSource.InvalidResponseCodeException &&
            ex.responseCode in setOf(401, 403, 404, 410)
        ) {
            return C.TIME_UNSET
        }
        if (!isOnline()) return 3_000L
        return when (loadErrorInfo.errorCount) {
            1 -> 500L
            2 -> 1_000L
            3 -> 2_000L
            4 -> 3_000L
            else -> 5_000L
        }
    }
}

/**
 * Thin live-radio wrapper around Android's standard [HttpDataSource] (matching Transistor's
 * DefaultHttpDataSource transport).
 *
 * When ExoPlayer retries an infinite progressive stream (Shoutcast/Icecast MP3/AAC/OGG),
 * `ProgressiveMediaPeriod` carries `dataSpec.position = bytesRead` forward, which causes
 * `HttpDataSource` to send a `Range: bytes=<offset>-` header that most live radio servers reject
 * or mis-handle. For unknown-length non-segmented live streams, we strip `position > 0` so
 * retries always reconnect cleanly at the live edge, and recover from HTTP 416 / PositionOutOfRange.
 */
@OptIn(UnstableApi::class)
internal class LiveRadioDataSource(
    private val upstream: HttpDataSource
) : DataSource {

    class Factory(
        private val upstreamFactory: HttpDataSource.Factory,
        private val transferListener: TransferListener? = null
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource {
            val upstream = upstreamFactory.createDataSource()
            return LiveRadioDataSource(upstream).apply {
                transferListener?.let { addTransferListener(it) }
            }
        }
    }

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    @Throws(IOException::class)
    override fun open(dataSpec: DataSpec): Long {
        val path = dataSpec.uri.path.orEmpty().lowercase(Locale.US)
        val isSegmentedOrBounded = dataSpec.length != C.LENGTH_UNSET.toLong() ||
            path.endsWith(".m3u8") ||
            path.endsWith(".ts") ||
            path.endsWith(".m4s") ||
            path.endsWith(".mp4") ||
            path.endsWith(".mpd")

        val effectiveSpec = if (!isSegmentedOrBounded && dataSpec.position > 0L) {
            dataSpec.buildUpon().setPosition(0L).build()
        } else {
            dataSpec
        }

        return try {
            upstream.open(effectiveSpec)
        } catch (ex: IOException) {
            val isRangeError = (ex is HttpDataSource.InvalidResponseCodeException && ex.responseCode == 416) ||
                DataSourceException.isCausedByPositionOutOfRange(ex)
            if (isRangeError && effectiveSpec.position > 0L) {
                try {
                    upstream.close()
                } catch (_: Throwable) {
                }
                val liveEdgeSpec = effectiveSpec.buildUpon()
                    .setPosition(0L)
                    .setLength(C.LENGTH_UNSET.toLong())
                    .build()
                upstream.open(liveEdgeSpec)
            } else {
                throw ex
            }
        }
    }

    @Throws(IOException::class)
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        return upstream.read(buffer, offset, length)
    }

    override fun getUri(): Uri? = upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    @Throws(IOException::class)
    override fun close() {
        upstream.close()
    }
}
