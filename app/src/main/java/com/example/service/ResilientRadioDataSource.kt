package com.example.service

import android.net.Uri
import android.util.Log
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
import java.io.EOFException
import java.io.FileNotFoundException
import java.io.IOException
import java.util.Locale

private const val MAX_LOAD_RETRIES = 60
private const val DIAG_TAG = "NightbandDiag"

/**
 * Load error policy for live internet radio: keeps retrying transient network drops in place
 * instead of aborting playback into IDLE/ERROR, and avoids treating live byte-offset resets
 * (e.g. HTTP 416 / PositionOutOfRange) as fatal errors.
 */
@OptIn(UnstableApi::class)
internal class RadioLoadErrorHandlingPolicy(
    private val isOnline: () -> Boolean = { true },
    private val onDiagnostic: ((String) -> Unit)? = null
) : DefaultLoadErrorHandlingPolicy(MAX_LOAD_RETRIES) {

    override fun getMinimumLoadableRetryCount(dataType: Int): Int = MAX_LOAD_RETRIES

    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val ex = loadErrorInfo.exception
        val rootCause = generateSequence<Throwable>(ex) { it.cause }.lastOrNull()
        val errDetail = "${ex.javaClass.simpleName}(${ex.message ?: ""})" +
            if (rootCause != null && rootCause !== ex) " <- ${rootCause.javaClass.simpleName}(${rootCause.message ?: ""})" else ""

        if (ex is ParserException ||
            ex is FileNotFoundException ||
            ex is HttpDataSource.CleartextNotPermittedException ||
            ex is Loader.UnexpectedLoaderException
        ) {
            Log.e(DIAG_TAG, "LoadError FATAL (count=${loadErrorInfo.errorCount}): $errDetail", ex)
            onDiagnostic?.invoke("Load FATAL: ${ex.javaClass.simpleName}")
            return C.TIME_UNSET
        }
        if (ex is HttpDataSource.InvalidResponseCodeException &&
            ex.responseCode in setOf(401, 403, 404, 410)
        ) {
            Log.e(DIAG_TAG, "LoadError HTTP ${ex.responseCode} FATAL (count=${loadErrorInfo.errorCount}): $errDetail", ex)
            onDiagnostic?.invoke("HTTP ${ex.responseCode} fatal")
            return C.TIME_UNSET
        }
        val online = isOnline()
        val delayMs = if (!online) {
            3_000L
        } else {
            when (loadErrorInfo.errorCount) {
                1 -> 500L
                2 -> 1_000L
                3 -> 2_000L
                4 -> 3_000L
                else -> 5_000L
            }
        }
        Log.w(
            DIAG_TAG,
            "LoadError RETRY #${loadErrorInfo.errorCount} in ${delayMs}ms (online=$online): $errDetail"
        )
        if (loadErrorInfo.errorCount == 1 || loadErrorInfo.errorCount % 5 == 0) {
            onDiagnostic?.invoke("Retry #${loadErrorInfo.errorCount} (${ex.javaClass.simpleName}, online=$online)")
        }
        return delayMs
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
 * retries always reconnect cleanly at the live edge, recover from HTTP 416 / PositionOutOfRange,
 * and convert silent mid-stream TCP FINs (`-1` EOF) into [EOFException] so Media3 retries in place
 * instead of terminating playback in `STATE_ENDED`.
 */
@OptIn(UnstableApi::class)
internal class LiveRadioDataSource(
    private val upstream: HttpDataSource,
    private val onDiagnostic: ((String) -> Unit)? = null
) : DataSource {

    private var currentIsSegmentedOrBounded = false
    private var openedContentLength = C.LENGTH_UNSET.toLong()
    private var bytesReadSinceOpen = 0L

    class Factory(
        private val upstreamFactory: HttpDataSource.Factory,
        private val transferListener: TransferListener? = null,
        private val onDiagnostic: ((String) -> Unit)? = null
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource {
            val upstream = upstreamFactory.createDataSource()
            return LiveRadioDataSource(upstream, onDiagnostic).apply {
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

        currentIsSegmentedOrBounded = isSegmentedOrBounded
        bytesReadSinceOpen = 0L

        val resultLength = try {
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
                Log.w(DIAG_TAG, "DataSource open failed (${effectiveSpec.uri}): ${ex.javaClass.simpleName}: ${ex.message}")
                throw ex
            }
        }

        openedContentLength = resultLength
        Log.i(
            DIAG_TAG,
            "DataSource open ok: code=${upstream.responseCode}, reqPos=${dataSpec.position}->${effectiveSpec.position}, len=$resultLength, seg=$isSegmentedOrBounded"
        )
        return resultLength
    }

    @Throws(IOException::class)
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val read = try {
            upstream.read(buffer, offset, length)
        } catch (ex: IOException) {
            Log.w(
                DIAG_TAG,
                "DataSource read error after ${bytesReadSinceOpen}B: ${ex.javaClass.simpleName}: ${ex.message}"
            )
            throw ex
        }
        if (read > 0) {
            bytesReadSinceOpen += read.toLong()
            return read
        }
        if (read == C.RESULT_END_OF_INPUT &&
            !currentIsSegmentedOrBounded &&
            openedContentLength == C.LENGTH_UNSET.toLong() &&
            bytesReadSinceOpen > 0L
        ) {
            Log.w(DIAG_TAG, "Live stream upstream EOF (-1) after ${bytesReadSinceOpen}B; converting to EOFException for retry")
            onDiagnostic?.invoke("Upstream EOF after ${bytesReadSinceOpen / 1024}KB -> retry")
            throw EOFException("Upstream closed live stream after $bytesReadSinceOpen bytes")
        }
        return read
    }

    override fun getUri(): Uri? = upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    @Throws(IOException::class)
    override fun close() {
        Log.i(DIAG_TAG, "DataSource close (bytesRead=$bytesReadSinceOpen)")
        upstream.close()
    }
}
