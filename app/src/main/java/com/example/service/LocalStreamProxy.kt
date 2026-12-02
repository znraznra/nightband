package com.example.service

import android.util.Log
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * In-process HTTP loopback proxy backed by OkHttp and a pre-allocated 1 MB circular ring buffer.
 *
 * Bridges remote Icecast/Shoutcast/HTTP radio streams over `127.0.0.1` into Android's native
 * [android.media.MediaPlayer], insulating the decoder from TLS/redirect quirks and short
 * 1–4 second screen-off Wi-Fi/cellular packet stalls.
 */
object LocalStreamProxy {

    private const val TAG = "LocalStreamProxy"
    private const val RING_BUFFER_CAPACITY = 1024 * 1024 // 1 MB (~64s at 128 kbps)
    private const val IO_CHUNK_BYTES = 16 * 1024
    private const val MAX_TRANSIENT_UPSTREAM_RETRIES = 2

    private val executor: ExecutorService = Executors.newCachedThreadPool()
    private val sessionCounter = AtomicInteger(0)
    private val clientCounter = AtomicInteger(0)
    private val bytesTransferredCounter = AtomicLong(0L)

    private val stateLock = Object()
    private val bufferLock = Object()

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var activeCall: Call? = null

    @Volatile
    private var activeClientSocket: Socket? = null

    @Volatile
    private var activeSessionId: Int = 0

    @Volatile
    private var activeClientId: Int = 0

    @Volatile
    private var ringBuffer: ByteArray? = null
    private var writePos: Int = 0
    private var readPos: Int = 0
    private var bufferedCount: Int = 0
    private var upstreamFinished: Boolean = false
    private var upstreamFailed: Boolean = false
    private var upstreamContentType: String = "audio/mpeg"

    fun start(remoteUrl: String, client: OkHttpClient): String {
        val sessionId = sessionCounter.incrementAndGet()
        synchronized(stateLock) {
            cleanupLocked()

            activeSessionId = sessionId
            upstreamFinished = false
            upstreamFailed = false
            upstreamContentType = "audio/mpeg"
            bytesTransferredCounter.set(0L)

            synchronized(bufferLock) {
                ringBuffer = ByteArray(RING_BUFFER_CAPACITY)
                writePos = 0
                readPos = 0
                bufferedCount = 0
            }

            val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
            val ss = ServerSocket(0, 4, loopback).apply {
                reuseAddress = true
            }
            serverSocket = ss
            val localPort = ss.localPort
            val headersLatch = CountDownLatch(1)

            executor.execute {
                pumpUpstream(sessionId, remoteUrl, client, headersLatch)
            }
            executor.execute {
                acceptLoop(sessionId, ss, headersLatch)
            }

            return "http://127.0.0.1:$localPort/stream"
        }
    }

    fun stop() {
        sessionCounter.incrementAndGet()
        synchronized(stateLock) {
            cleanupLocked()
            activeSessionId = 0
        }
    }

    fun isRunning(): Boolean = activeSessionId > 0 && serverSocket?.isClosed == false

    fun getBufferedBytes(): Int {
        if (!isRunning()) return 0
        synchronized(bufferLock) {
            return bufferedCount
        }
    }

    fun consumeTransferredBytes(): Long = bytesTransferredCounter.getAndSet(0L)

    private fun cleanupLocked() {
        try {
            activeCall?.cancel()
        } catch (_: Exception) {
        }
        activeCall = null

        try {
            activeClientSocket?.close()
        } catch (_: Exception) {
        }
        activeClientSocket = null

        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null

        synchronized(bufferLock) {
            upstreamFinished = true
            bufferedCount = 0
            writePos = 0
            readPos = 0
            ringBuffer = null
            bufferLock.notifyAll()
        }
    }

    private fun pumpUpstream(
        sessionId: Int,
        remoteUrl: String,
        client: OkHttpClient,
        headersLatch: CountDownLatch
    ) {
        var retries = 0
        var totalReceived = 0L
        var latchReleased = false

        fun releaseLatch() {
            if (!latchReleased) {
                latchReleased = true
                headersLatch.countDown()
            }
        }

        val chunk = ByteArray(IO_CHUNK_BYTES)
        try {
            while (activeSessionId == sessionId) {
                val request = Request.Builder()
                    .url(remoteUrl)
                    .header("User-Agent", "NightbandRadio/1.0 (Android; OkHttpProxy)")
                    .header("Icy-MetaData", "0")
                    .header("Accept", "*/*")
                    .build()

                val call = client.newCall(request)
                activeCall = call

                try {
                    call.execute().use { response ->
                        if (!response.isSuccessful) {
                            Log.w(TAG, "Upstream HTTP ${response.code} for $remoteUrl")
                            if (totalReceived == 0L) {
                                upstreamFailed = true
                            }
                            releaseLatch()
                            return
                        }

                        val rawCt = response.header("Content-Type")
                            ?.substringBefore(';')
                            ?.trim()
                            ?.takeIf { it.isNotBlank() && !it.equals("application/octet-stream", true) }
                        if (rawCt != null) {
                            upstreamContentType = rawCt
                        }
                        releaseLatch()

                        val stream: InputStream = response.body?.byteStream() ?: run {
                            if (totalReceived == 0L) upstreamFailed = true
                            return
                        }

                        var receivedThisConn = 0L
                        while (activeSessionId == sessionId) {
                            val read = stream.read(chunk)
                            if (read < 0) break
                            if (read == 0) continue

                            totalReceived += read
                            receivedThisConn += read
                            bytesTransferredCounter.addAndGet(read.toLong())
                            if (receivedThisConn > 32 * 1024L) {
                                retries = 0
                            }
                            if (!writeToRingBuffer(sessionId, chunk, read)) {
                                return
                            }
                        }
                    }
                } catch (e: IOException) {
                    if (activeSessionId != sessionId) return
                    Log.w(TAG, "Upstream IO blip ($retries): ${e.message}")
                    if (totalReceived == 0L) {
                        upstreamFailed = true
                        releaseLatch()
                        return
                    }
                }

                if (activeSessionId != sessionId) return

                // If stream already established audio, attempt brief seamless reconnect while
                // the 1 MB ring buffer continues feeding MediaPlayer without audible gaps.
                if (totalReceived >= IO_CHUNK_BYTES && retries < MAX_TRANSIENT_UPSTREAM_RETRIES) {
                    retries++
                    try {
                        Thread.sleep(350L)
                    } catch (_: InterruptedException) {
                        return
                    }
                } else {
                    break
                }
            }
        } catch (e: Exception) {
            if (activeSessionId == sessionId) {
                Log.w(TAG, "Unexpected proxy upstream error", e)
                if (totalReceived == 0L) upstreamFailed = true
            }
        } finally {
            releaseLatch()
            synchronized(bufferLock) {
                if (activeSessionId == sessionId || activeSessionId == 0) {
                    upstreamFinished = true
                    bufferLock.notifyAll()
                }
            }
        }
    }

    private fun writeToRingBuffer(sessionId: Int, data: ByteArray, length: Int): Boolean {
        var offset = 0
        while (offset < length && activeSessionId == sessionId) {
            synchronized(bufferLock) {
                val buf = ringBuffer ?: return false
                while (bufferedCount >= buf.size && activeSessionId == sessionId) {
                    try {
                        bufferLock.wait(250L)
                    } catch (_: InterruptedException) {
                        return false
                    }
                }
                if (activeSessionId != sessionId) return false

                val free = buf.size - bufferedCount
                val toWrite = minOf(free, length - offset)
                val firstPart = minOf(toWrite, buf.size - writePos)
                System.arraycopy(data, offset, buf, writePos, firstPart)
                val secondPart = toWrite - firstPart
                if (secondPart > 0) {
                    System.arraycopy(data, offset + firstPart, buf, 0, secondPart)
                }
                writePos = (writePos + toWrite) % buf.size
                bufferedCount += toWrite
                offset += toWrite
                bufferLock.notifyAll()
            }
        }
        return activeSessionId == sessionId
    }

    private fun acceptLoop(sessionId: Int, ss: ServerSocket, headersLatch: CountDownLatch) {
        try {
            while (activeSessionId == sessionId && !ss.isClosed) {
                val socket = try {
                    ss.accept()
                } catch (_: IOException) {
                    break
                }
                executor.execute {
                    handleClientConnection(sessionId, socket, headersLatch)
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun handleClientConnection(
        sessionId: Int,
        socket: Socket,
        headersLatch: CountDownLatch
    ) {
        try {
            socket.soTimeout = 15_000
            val input = BufferedInputStream(socket.getInputStream())
            val requestLine = readHttpRequestLine(input)
            if (requestLine.isNullOrBlank()) {
                socket.close()
                return
            }

            val method = requestLine.substringBefore(' ').uppercase(Locale.US)
            // Drain remaining request headers until empty line
            while (true) {
                val line = readHttpRequestLine(input) ?: break
                if (line.isEmpty()) break
            }

            val latchOk = headersLatch.await(12, TimeUnit.SECONDS)
            val out = socket.getOutputStream()

            if (!latchOk || upstreamFailed || activeSessionId != sessionId) {
                out.write("HTTP/1.1 502 Bad Gateway\r\nConnection: close\r\n\r\n".toByteArray())
                out.flush()
                socket.close()
                return
            }

            val ct = upstreamContentType
            val responseHeaders = (
                "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: $ct\r\n" +
                    "Accept-Ranges: none\r\n" +
                    "Cache-Control: no-store\r\n" +
                    "Connection: close\r\n\r\n"
                ).toByteArray(Charsets.US_ASCII)
            out.write(responseHeaders)
            out.flush()

            if (method == "HEAD") {
                socket.close()
                return
            }

            val myClientId = clientCounter.incrementAndGet()
            activeClientId = myClientId
            activeClientSocket?.let { old ->
                if (old !== socket) {
                    try {
                        old.close()
                    } catch (_: Exception) {
                    }
                }
            }
            activeClientSocket = socket

            val readChunk = ByteArray(IO_CHUNK_BYTES)
            while (activeSessionId == sessionId && activeClientId == myClientId) {
                var bytesToSend = 0
                var done = false
                synchronized(bufferLock) {
                    while (bufferedCount == 0 && !upstreamFinished && activeSessionId == sessionId && activeClientId == myClientId) {
                        try {
                            bufferLock.wait(250L)
                        } catch (_: InterruptedException) {
                            done = true
                            break
                        }
                    }
                    val buf = ringBuffer
                    if (buf == null || activeSessionId != sessionId || activeClientId != myClientId) {
                        done = true
                    } else if (bufferedCount == 0 && upstreamFinished) {
                        done = true
                    } else {
                        bytesToSend = minOf(bufferedCount, readChunk.size)
                        val firstPart = minOf(bytesToSend, buf.size - readPos)
                        System.arraycopy(buf, readPos, readChunk, 0, firstPart)
                        val secondPart = bytesToSend - firstPart
                        if (secondPart > 0) {
                            System.arraycopy(buf, 0, readChunk, firstPart, secondPart)
                        }
                        readPos = (readPos + bytesToSend) % buf.size
                        bufferedCount -= bytesToSend
                        bufferLock.notifyAll()
                    }
                }

                if (done) break
                if (bytesToSend > 0) {
                    out.write(readChunk, 0, bytesToSend)
                }
            }
            out.flush()
        } catch (_: IOException) {
            // Normal client disconnect (e.g. pause, stop, or NuPlayer probe socket close)
        } catch (e: Exception) {
            Log.w(TAG, "Client stream loop error", e)
        } finally {
            try {
                socket.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun readHttpRequestLine(input: InputStream): String? {
        val baos = ByteArrayOutputStream(128)
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (baos.size() == 0) null else baos.toString("US-ASCII")
            }
            if (b == '\n'.code) {
                val bytes = baos.toByteArray()
                val len = if (bytes.isNotEmpty() && bytes[bytes.lastIndex] == '\r'.code.toByte()) {
                    bytes.size - 1
                } else {
                    bytes.size
                }
                return String(bytes, 0, len, Charsets.US_ASCII)
            }
            baos.write(b)
            if (baos.size() > 4096) break
        }
        return baos.toString("US-ASCII")
    }
}
