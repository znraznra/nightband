package com.example.service

import android.net.Uri
import android.os.Process
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.Loader
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.EOFException
import java.io.FileNotFoundException
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * Custom load error policy that aggressively retries transient HLS segment timeouts and
 * network glitches inside the 12-second buffer cushion instead of letting ExoPlayer stall at 0ms.
 */
@OptIn(UnstableApi::class)
internal class RadioLoadErrorHandlingPolicy(
    private val resilient: Boolean = false,
    private val isOnline: () -> Boolean = { true }
) : DefaultLoadErrorHandlingPolicy(8) {

    // Resilient (beta) mode mirrors RadioDroid: keep retrying the load in place instead of surfacing
    // a player error that tears the stream down. Roughly 2 minutes online or 3 minutes while offline.
    override fun getMinimumLoadableRetryCount(dataType: Int): Int = if (resilient) 60 else 8

    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val ex = loadErrorInfo.exception
        if (ex is ParserException ||
            ex is FileNotFoundException ||
            ex is HttpDataSource.CleartextNotPermittedException ||
            ex is Loader.UnexpectedLoaderException ||
            DataSourceException.isCausedByPositionOutOfRange(ex)
        ) {
            return C.TIME_UNSET
        }
        if (ex is HttpDataSource.InvalidResponseCodeException &&
            ex.responseCode in setOf(401, 403, 404, 410)
        ) {
            return C.TIME_UNSET
        }
        if (resilient) {
            // Each retry is a real reconnect attempt, so a wrong "offline" guess only slows retries down.
            if (!isOnline()) return 3_000L
            return when (loadErrorInfo.errorCount) {
                1 -> 100L
                2 -> 250L
                3 -> 600L
                4 -> 1_200L
                else -> 2_000L
            }
        }
        return when (loadErrorInfo.errorCount) {
            1 -> 250L
            2 -> 600L
            3 -> 1_200L
            4 -> 2_000L
            else -> 3_000L
        }
    }
}

/**
 * Resilient DataSource that passes HLS/finite/stateful streams straight through to OkHttp
 * while shielding infinite live MP3/AAC Icecast streams with a 1 MB in-process ring buffer
 * and fast frame-aligned socket recovery (~6s stall detection) so screen-off TCP backoffs
 * are swapped silently before playback drains to 0ms.
 */
@OptIn(UnstableApi::class)
internal class ResilientRadioDataSource(
    private val httpClient: OkHttpClient,
    private val userAgent: String,
    private val onDiagnostic: ((String) -> Unit)? = null
) : BaseDataSource(/* isNetwork = */ true) {

    class Factory(
        private val httpClient: OkHttpClient,
        private val userAgent: String,
        private val transferListener: TransferListener? = null,
        private val onDiagnostic: ((String) -> Unit)? = null
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource {
            return ResilientRadioDataSource(httpClient, userAgent, onDiagnostic).apply {
                transferListener?.let { addTransferListener(it) }
            }
        }
    }

    @Volatile
    private var activeCall: Call? = null

    private val trackingCallFactory = Call.Factory { request: Request ->
        httpClient.newCall(request).also { call ->
            activeCall = call
        }
    }

    private val upstreamFactory = OkHttpDataSource.Factory(trackingCallFactory)
        .setUserAgent(userAgent)

    private var directUpstream: HttpDataSource? = null
    private var ringBuffer: ByteRingBuffer? = null
    private var pumpThread: Thread? = null

    @Volatile
    private var closed = false

    private val sessionGen = AtomicInteger(0)
    private var bufferedMode = false
    private var activeUri: Uri? = null
    private var exposedHeaders: Map<String, List<String>> = emptyMap()

    @Throws(IOException::class)
    override fun open(dataSpec: DataSpec): Long {
        closed = false
        val myGen = sessionGen.incrementAndGet()
        transferInitializing(dataSpec)

        val path = dataSpec.uri.path.orEmpty().lowercase(Locale.US)
        val isSegmentedOrBounded = dataSpec.position > 0L ||
            dataSpec.length != C.LENGTH_UNSET.toLong() ||
            path.endsWith(".m3u8") ||
            path.endsWith(".ts") ||
            path.endsWith(".m4s") ||
            path.endsWith(".mp4")

        if (isSegmentedOrBounded) {
            val upstream = upstreamFactory.createDataSource()
            directUpstream = upstream
            bufferedMode = false
            val len = upstream.open(dataSpec)
            activeUri = upstream.uri ?: dataSpec.uri
            exposedHeaders = upstream.responseHeaders
            transferStarted(dataSpec)
            return len
        }

        // Strip Icy-MetaData request header so Icecast servers emit clean raw audio frames
        val cleanHeaders = dataSpec.httpRequestHeaders.filterKeys {
            !it.equals("Icy-MetaData", ignoreCase = true)
        }
        val cleanSpec = if (cleanHeaders.size != dataSpec.httpRequestHeaders.size) {
            dataSpec.buildUpon().setHttpRequestHeaders(cleanHeaders).build()
        } else {
            dataSpec
        }

        val initialUpstream = upstreamFactory.createDataSource()
        val openedLength = initialUpstream.open(cleanSpec)
        val rawHeaders = initialUpstream.responseHeaders
        val contentType = headerIgnoreCase(rawHeaders, "Content-Type")
            ?.lowercase(Locale.US)
            .orEmpty()

        val initialCodec = inferCodec(contentType, path)
        val isInfiniteLiveAudio = openedLength == C.LENGTH_UNSET.toLong() &&
            isFrameSpliceableCodec(contentType, initialCodec)

        if (!isInfiniteLiveAudio) {
            directUpstream = initialUpstream
            bufferedMode = false
            activeUri = initialUpstream.uri ?: dataSpec.uri
            exposedHeaders = rawHeaders
            transferStarted(dataSpec)
            return openedLength
        }

        // Confirmed infinite live MP3 or AAC stream: hand initialUpstream off to background pump
        bufferedMode = true
        activeUri = initialUpstream.uri ?: dataSpec.uri
        exposedHeaders = rawHeaders.filterKeys { !it.equals("icy-metaint", ignoreCase = true) }

        val initialMetaInt = headerIgnoreCase(rawHeaders, "icy-metaint")?.trim()?.toIntOrNull() ?: 0
        val ring = ByteRingBuffer(capacity = 1024 * 1024)
        ringBuffer = ring

        val thread = Thread(
            {
                try {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                } catch (_: Throwable) {
                }
                runPumpLoop(myGen, cleanSpec, initialUpstream, initialMetaInt, initialCodec, ring)
            },
            "NightbandStreamPump-${pumpThreadCounter.incrementAndGet()}"
        ).apply {
            isDaemon = true
        }
        pumpThread = thread
        thread.start()

        transferStarted(dataSpec)
        return C.LENGTH_UNSET.toLong()
    }

    @Throws(IOException::class)
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val bytesRead = if (bufferedMode) {
            val ring = ringBuffer ?: return C.RESULT_END_OF_INPUT
            ring.read(buffer, offset, length)
        } else {
            val upstream = directUpstream ?: return C.RESULT_END_OF_INPUT
            upstream.read(buffer, offset, length)
        }
        if (bytesRead > 0) {
            bytesTransferred(bytesRead)
        }
        return bytesRead
    }

    override fun getUri(): Uri? = activeUri

    override fun getResponseHeaders(): Map<String, List<String>> = exposedHeaders

    override fun close() {
        val wasOpen = activeUri != null || directUpstream != null || ringBuffer != null
        closed = true
        sessionGen.incrementAndGet()
        bufferedMode = false
        activeUri = null
        exposedHeaders = emptyMap()

        ringBuffer?.close()
        ringBuffer = null

        // Thread-safe OkHttp cancellation unblocks pumpThread socket I/O without cross-thread DataSource access
        try {
            activeCall?.cancel()
        } catch (_: Throwable) {
        }
        activeCall = null

        pumpThread?.interrupt()
        pumpThread = null

        val toCloseDirect = directUpstream
        directUpstream = null
        try {
            toCloseDirect?.close()
        } catch (_: Throwable) {
        }

        if (wasOpen) {
            transferEnded()
        }
    }

    private fun runPumpLoop(
        myGen: Int,
        cleanSpec: DataSpec,
        firstUpstream: HttpDataSource,
        firstMetaInt: Int,
        initialCodec: StreamFrameCodec,
        ring: ByteRingBuffer
    ) {
        var currentUpstream: HttpDataSource? = firstUpstream
        var currentMetaInt = firstMetaInt
        val detectedCodec = initialCodec
        // Pass initial healthy connection verbatim (minus ICY metadata); engage AudioFrameAccumulator
        // ONLY on socket reconnects to cleanly discard Icecast burst headers / torn leading fragments.
        var reconnectAccumulator: AudioFrameAccumulator? = null
        var consecutiveSwapFailures = 0
        val readBuf = ByteArray(16 * 1024)

        fun isSessionActive(): Boolean =
            !closed && sessionGen.get() == myGen && !Thread.currentThread().isInterrupted

        while (isSessionActive()) {
            try {
                val upstream = currentUpstream ?: run {
                    val fresh = upstreamFactory.createDataSource()
                    fresh.open(cleanSpec)
                    currentMetaInt = headerIgnoreCase(fresh.responseHeaders, "icy-metaint")
                        ?.trim()
                        ?.toIntOrNull() ?: 0
                    reconnectAccumulator = AudioFrameAccumulator(
                        initialCodec = detectedCodec,
                        isReconnect = true
                    )
                    currentUpstream = fresh
                    fresh
                }

                val stripper = if (currentMetaInt > 0) IcyMetadataStripper(currentMetaInt) else null
                var lastProgressMs = monotonicMs()

                while (isSessionActive()) {
                    val n = upstream.read(readBuf, 0, readBuf.size)
                    if (n == C.RESULT_END_OF_INPUT) {
                        throw EOFException("Live stream reached unexpected EOF")
                    }
                    if (n > 0) {
                        var emittedAny = false
                        val writeChunk: (ByteArray, Int, Int) -> Unit = { chunk, off, len ->
                            if (len > 0) {
                                emittedAny = true
                                ring.write(chunk, off, len)
                            }
                        }
                        val acc = reconnectAccumulator
                        if (stripper != null) {
                            stripper.process(readBuf, 0, n) { audio, off, len ->
                                if (acc != null) {
                                    acc.feed(audio, off, len, writeChunk)
                                } else {
                                    writeChunk(audio, off, len)
                                }
                            }
                        } else if (acc != null) {
                            acc.feed(readBuf, 0, n, writeChunk)
                        } else {
                            writeChunk(readBuf, 0, n)
                        }

                        val nowMs = monotonicMs()
                        if (emittedAny) {
                            consecutiveSwapFailures = 0
                            lastProgressMs = nowMs
                        } else if (nowMs - lastProgressMs > ZOMBIE_STALL_MS) {
                            throw SocketTimeoutException("Zombie stream trickle stall")
                        }
                    }
                }
            } catch (t: Throwable) {
                try {
                    currentUpstream?.close()
                } catch (_: Throwable) {
                }
                currentUpstream = null

                if (!isSessionActive()) {
                    break
                }

                if (t is HttpDataSource.InvalidResponseCodeException &&
                    t.responseCode in setOf(401, 403, 404, 410)
                ) {
                    ring.fail(t)
                    break
                }

                consecutiveSwapFailures++
                if (consecutiveSwapFailures > MAX_CONSECUTIVE_SWAPS) {
                    ring.fail(t)
                    break
                }

                if (consecutiveSwapFailures == 1 || consecutiveSwapFailures == 3) {
                    onDiagnostic?.invoke("Stream stall -> background swap (#$consecutiveSwapFailures)")
                }

                val retryDelayMs = when (consecutiveSwapFailures) {
                    1 -> 200L
                    2 -> 500L
                    3 -> 1_000L
                    else -> 2_000L
                }
                try {
                    Thread.sleep(retryDelayMs)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
            }
        }

        try {
            currentUpstream?.close()
        } catch (_: Throwable) {
        }
        if (!closed && sessionGen.get() == myGen) {
            ring.markEof()
        }
    }

    private fun monotonicMs(): Long = System.nanoTime() / 1_000_000L

    private fun headerIgnoreCase(headers: Map<String, List<String>>, name: String): String? {
        return headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }
            ?.value
            ?.firstOrNull()
    }

    private fun inferCodec(contentType: String, path: String): StreamFrameCodec {
        return when {
            contentType.contains("mpeg") || contentType.contains("mp3") -> StreamFrameCodec.MP3
            contentType.contains("aac") -> StreamFrameCodec.AAC_ADTS
            path.endsWith(".mp3") -> StreamFrameCodec.MP3
            path.endsWith(".aac") -> StreamFrameCodec.AAC_ADTS
            else -> StreamFrameCodec.UNKNOWN
        }
    }

    private fun isFrameSpliceableCodec(contentType: String, inferred: StreamFrameCodec): Boolean {
        if (contentType.contains("ogg") ||
            contentType.contains("opus") ||
            contentType.contains("flac") ||
            contentType.contains("mpegurl") ||
            contentType.contains("mp2t") ||
            contentType.contains("text/")
        ) {
            return false
        }
        return inferred != StreamFrameCodec.UNKNOWN
    }

    private companion object {
        private const val ZOMBIE_STALL_MS = 6_500L
        private const val MAX_CONSECUTIVE_SWAPS = 6
        private val pumpThreadCounter = AtomicInteger(0)
    }
}
