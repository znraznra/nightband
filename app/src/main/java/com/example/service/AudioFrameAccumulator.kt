package com.example.service

import java.io.InterruptedIOException
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

enum class StreamFrameCodec {
    UNKNOWN,
    MP3,
    AAC_ADTS
}

/**
 * Strips interleaved Icecast ICY metadata blocks (`icy-metaint`) so the downstream
 * frame accumulator and ExoPlayer extractors always receive pure audio bytes.
 */
internal class IcyMetadataStripper(
    private val metaIntervalBytes: Int
) {
    private var audioRemaining = metaIntervalBytes
    private var metaBytesRemaining = -1

    fun process(input: ByteArray, offset: Int, length: Int, onAudio: (ByteArray, Int, Int) -> Unit) {
        if (metaIntervalBytes <= 0) {
            if (length > 0) onAudio(input, offset, length)
            return
        }

        var pos = offset
        val end = offset + length
        while (pos < end) {
            if (metaBytesRemaining < 0) {
                // Reading audio chunk up to audioRemaining
                if (audioRemaining > 0) {
                    val toCopy = minOf(audioRemaining, end - pos)
                    onAudio(input, pos, toCopy)
                    pos += toCopy
                    audioRemaining -= toCopy
                } else {
                    // Single length byte * 16
                    val metaLen = (input[pos].toInt() and 0xFF) * 16
                    pos++
                    if (metaLen == 0) {
                        audioRemaining = metaIntervalBytes
                    } else {
                        metaBytesRemaining = metaLen
                    }
                }
            } else {
                // Skipping metadata payload bytes
                val toSkip = minOf(metaBytesRemaining, end - pos)
                pos += toSkip
                metaBytesRemaining -= toSkip
                if (metaBytesRemaining == 0) {
                    metaBytesRemaining = -1
                    audioRemaining = metaIntervalBytes
                }
            }
        }
    }
}

/**
 * Buffers incoming MP3 or AAC-ADTS network chunks and emits ONLY complete, frame-verified
 * audio frames. When a live Icecast TCP socket stalls and is replaced mid-stream, any
 * torn trailing frame from the dead socket is discarded and the new socket syncs cleanly
 * on two consecutive valid audio frames before emitting bytes.
 */
internal class AudioFrameAccumulator(
    initialCodec: StreamFrameCodec = StreamFrameCodec.UNKNOWN,
    private val isReconnect: Boolean = false,
    private val maxProbeBytes: Int = 24 * 1024
) {
    var detectedCodec: StreamFrameCodec = initialCodec
        private set

    var isSynced: Boolean = false
        private set

    var bypassPassthrough: Boolean = false
        private set

    private var buf = ByteArray(16 * 1024)
    private var size = 0
    private var totalFedWithoutSync = 0
    private var id3SkipRemaining = 0

    fun feed(data: ByteArray, offset: Int, length: Int, emit: (ByteArray, Int, Int) -> Unit) {
        if (length <= 0) return
        if (bypassPassthrough) {
            emit(data, offset, length)
            return
        }

        var srcPos = offset
        var srcLen = length

        // Skip any remaining ID3v2 tag bytes on reconnect (or before first frame)
        if (id3SkipRemaining > 0) {
            val skip = minOf(id3SkipRemaining, srcLen)
            srcPos += skip
            srcLen -= skip
            id3SkipRemaining -= skip
            if (srcLen <= 0) return
        }

        appendToBuf(data, srcPos, srcLen)
        drainCompleteFrames(emit)
    }

    private fun appendToBuf(data: ByteArray, offset: Int, length: Int) {
        if (size + length > buf.size) {
            var newCap = buf.size * 2
            while (newCap < size + length) newCap *= 2
            buf = buf.copyOf(newCap)
        }
        System.arraycopy(data, offset, buf, size, length)
        size += length
    }

    private fun drainCompleteFrames(emit: (ByteArray, Int, Int) -> Unit) {
        var cursor = 0

        while (cursor < size) {
            if (!isSynced) {
                // Skip ID3v2 header at sync boundary if present (common at Icecast connect)
                val id3Size = parseId3v2TotalSize(buf, cursor, size)
                if (id3Size > 0) {
                    if (cursor + id3Size <= size) {
                        cursor += id3Size
                        continue
                    } else {
                        id3SkipRemaining = (cursor + id3Size) - size
                        cursor = size
                        break
                    }
                } else if (id3Size == NEED_MORE_BYTES) {
                    break
                }

                // Scan for 2 consecutive valid audio frames
                val sync = findTwoFrameSync(cursor)
                if (sync != null) {
                    cursor = sync.offset
                    detectedCodec = sync.codec
                    isSynced = true
                    totalFedWithoutSync = 0
                } else {
                    // Keep last 8 KB for rolling sync search; if initial connect exceeds probe limit, fall back cleanly
                    val unparsed = size - cursor
                    totalFedWithoutSync += maxOf(0, unparsed - 64)
                    if (!isReconnect && totalFedWithoutSync >= maxProbeBytes) {
                        bypassPassthrough = true
                        emit(buf, cursor, size - cursor)
                        cursor = size
                        break
                    }
                    if (unparsed > 8192) {
                        cursor = size - 8192
                    }
                    break
                }
            }

            // Now synced: emit complete valid frames one by one
            val frameSize = parseFrameSize(buf, cursor, size, detectedCodec)
            when {
                frameSize > 0 && cursor + frameSize <= size -> {
                    emit(buf, cursor, frameSize)
                    cursor += frameSize
                }
                frameSize == NEED_MORE_BYTES -> {
                    break
                }
                else -> {
                    // Lost sync inside stream (rare junk/tag); re-acquire cleanly
                    isSynced = false
                    cursor++
                }
            }
        }

        if (cursor > 0) {
            val remaining = size - cursor
            if (remaining > 0) {
                System.arraycopy(buf, cursor, buf, 0, remaining)
            }
            size = remaining
        }
    }

    private data class SyncMatch(val offset: Int, val codec: StreamFrameCodec)

    private fun findTwoFrameSync(start: Int): SyncMatch? {
        val tryCodecs = when (detectedCodec) {
            StreamFrameCodec.MP3 -> arrayOf(StreamFrameCodec.MP3)
            StreamFrameCodec.AAC_ADTS -> arrayOf(StreamFrameCodec.AAC_ADTS)
            StreamFrameCodec.UNKNOWN -> arrayOf(StreamFrameCodec.MP3, StreamFrameCodec.AAC_ADTS)
        }

        var i = start
        while (i + 7 < size) {
            if ((buf[i].toInt() and 0xFF) == 0xFF) {
                for (codec in tryCodecs) {
                    val f1 = parseFrameSize(buf, i, size, codec)
                    if (f1 > 0 && i + f1 + 4 <= size) {
                        val f2 = parseFrameSize(buf, i + f1, size, codec)
                        if (f2 > 0) {
                            return SyncMatch(i, codec)
                        }
                    }
                }
            }
            i++
        }
        return null
    }

    internal companion object {
        private const val NEED_MORE_BYTES = -2
        private const val INVALID_FRAME = -1

        private val MPEG1_L1_BITRATES = intArrayOf(0, 32, 64, 96, 128, 160, 192, 224, 256, 288, 320, 352, 384, 416, 448)
        private val MPEG1_L2_BITRATES = intArrayOf(0, 32, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384)
        private val MPEG1_L3_BITRATES = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)
        private val MPEG2_L1_BITRATES = intArrayOf(0, 32, 48, 56, 64, 80, 96, 112, 128, 144, 160, 176, 192, 224, 256)
        private val MPEG2_L23_BITRATES = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160)

        private val MPEG1_SAMPLE_RATES = intArrayOf(44100, 48000, 32000)
        private val MPEG2_SAMPLE_RATES = intArrayOf(22050, 24000, 16000)
        private val MPEG25_SAMPLE_RATES = intArrayOf(11025, 12000, 8000)

        fun parseId3v2TotalSize(data: ByteArray, offset: Int, limit: Int): Int {
            if (limit - offset < 3) return NEED_MORE_BYTES
            if (data[offset] != 0x49.toByte() ||
                data[offset + 1] != 0x44.toByte() ||
                data[offset + 2] != 0x33.toByte()
            ) {
                return INVALID_FRAME
            }
            if (limit - offset < 10) return NEED_MORE_BYTES
            val flags = data[offset + 5].toInt() and 0xFF
            val footerSize = if ((flags and 0x10) != 0) 10 else 0
            val b6 = data[offset + 6].toInt() and 0x7F
            val b7 = data[offset + 7].toInt() and 0x7F
            val b8 = data[offset + 8].toInt() and 0x7F
            val b9 = data[offset + 9].toInt() and 0x7F
            val payload = (b6 shl 21) or (b7 shl 14) or (b8 shl 7) or b9
            return 10 + payload + footerSize
        }

        fun parseFrameSize(
            data: ByteArray,
            offset: Int,
            limit: Int,
            codec: StreamFrameCodec
        ): Int {
            return when (codec) {
                StreamFrameCodec.MP3 -> parseMp3FrameSize(data, offset, limit)
                StreamFrameCodec.AAC_ADTS -> parseAdtsFrameSize(data, offset, limit)
                StreamFrameCodec.UNKNOWN -> INVALID_FRAME
            }
        }

        fun parseMp3FrameSize(data: ByteArray, offset: Int, limit: Int): Int {
            if (limit - offset < 4) return NEED_MORE_BYTES
            val b0 = data[offset].toInt() and 0xFF
            val b1 = data[offset + 1].toInt() and 0xFF
            if (b0 != 0xFF || (b1 and 0xE0) != 0xE0) return INVALID_FRAME

            val versionId = (b1 ushr 3) and 0x03
            val layer = (b1 ushr 1) and 0x03
            if (versionId == 1 || layer == 0) return INVALID_FRAME

            val b2 = data[offset + 2].toInt() and 0xFF
            val bitrateIdx = (b2 ushr 4) and 0x0F
            val sampleRateIdx = (b2 ushr 2) and 0x03
            val padding = (b2 ushr 1) and 0x01
            if (bitrateIdx !in 1..14 || sampleRateIdx !in 0..2) return INVALID_FRAME

            val bitrateKbps = when {
                versionId == 3 && layer == 3 -> MPEG1_L1_BITRATES[bitrateIdx]
                versionId == 3 && layer == 2 -> MPEG1_L2_BITRATES[bitrateIdx]
                versionId == 3 && layer == 1 -> MPEG1_L3_BITRATES[bitrateIdx]
                layer == 3 -> MPEG2_L1_BITRATES[bitrateIdx]
                else -> MPEG2_L23_BITRATES[bitrateIdx]
            }
            val sampleRate = when (versionId) {
                3 -> MPEG1_SAMPLE_RATES[sampleRateIdx]
                2 -> MPEG2_SAMPLE_RATES[sampleRateIdx]
                else -> MPEG25_SAMPLE_RATES[sampleRateIdx]
            }

            val bitrateBps = bitrateKbps * 1000
            val size = when {
                layer == 3 -> ((12 * bitrateBps) / sampleRate + padding) * 4
                versionId != 3 && layer == 1 -> (72 * bitrateBps) / sampleRate + padding
                else -> (144 * bitrateBps) / sampleRate + padding
            }
            return if (size in 24..4096) size else INVALID_FRAME
        }

        fun parseAdtsFrameSize(data: ByteArray, offset: Int, limit: Int): Int {
            if (limit - offset < 7) return NEED_MORE_BYTES
            val b0 = data[offset].toInt() and 0xFF
            val b1 = data[offset + 1].toInt() and 0xFF
            if (b0 != 0xFF || (b1 and 0xF6) != 0xF0) return INVALID_FRAME

            val b2 = data[offset + 2].toInt() and 0xFF
            val sampleFreqIdx = (b2 ushr 2) and 0x0F
            if (sampleFreqIdx > 12) return INVALID_FRAME

            val protectionAbsent = b1 and 0x01
            val minHeader = if (protectionAbsent == 0) 9 else 7
            val b3 = data[offset + 3].toInt() and 0xFF
            val b4 = data[offset + 4].toInt() and 0xFF
            val b5 = data[offset + 5].toInt() and 0xFF

            val frameLen = ((b3 and 0x03) shl 11) or (b4 shl 3) or ((b5 and 0xE0) ushr 5)
            return if (frameLen in minHeader..8192) frameLen else INVALID_FRAME
        }
    }
}

/**
 * Bounded circular byte FIFO buffer for decoupled stream pumping (~1 MB fixed footprint
 * for 128 MB RAM compliance) with blocking read/write, clean shutdown, and interruption.
 */
internal class ByteRingBuffer(
    val capacity: Int = 1024 * 1024
) {
    private val buffer = ByteArray(capacity)
    private var readPos = 0
    private var writePos = 0
    private var count = 0
    private var eof = false
    private var closed = false
    private var failure: Throwable? = null

    private val lock = ReentrantLock()
    private val notEmpty = lock.newCondition()
    private val notFull = lock.newCondition()

    fun availableBytes(): Int = lock.withLock { count }

    fun write(src: ByteArray, offset: Int, length: Int): Boolean {
        if (length <= 0) return true
        var srcOffset = offset
        var remaining = length
        lock.withLock {
            while (remaining > 0) {
                while (count == capacity && !closed && !eof && failure == null) {
                    try {
                        notFull.await()
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return false
                    }
                }
                if (closed || eof || failure != null) return false

                val free = capacity - count
                val chunk = minOf(remaining, free)
                val firstPart = minOf(chunk, capacity - writePos)
                System.arraycopy(src, srcOffset, buffer, writePos, firstPart)
                val secondPart = chunk - firstPart
                if (secondPart > 0) {
                    System.arraycopy(src, srcOffset + firstPart, buffer, 0, secondPart)
                }
                writePos = (writePos + chunk) % capacity
                count += chunk
                srcOffset += chunk
                remaining -= chunk
                notEmpty.signalAll()
            }
            return true
        }
    }

    @Throws(java.io.IOException::class)
    fun read(dst: ByteArray, offset: Int, length: Int): Int {
        if (length <= 0) return 0
        lock.withLock {
            while (count == 0 && !eof && !closed && failure == null) {
                try {
                    notEmpty.await()
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw InterruptedIOException("Stream read interrupted")
                }
            }
            if (count > 0) {
                val toRead = minOf(length, count)
                val firstPart = minOf(toRead, capacity - readPos)
                System.arraycopy(buffer, readPos, dst, offset, firstPart)
                val secondPart = toRead - firstPart
                if (secondPart > 0) {
                    System.arraycopy(buffer, 0, dst, offset + firstPart, secondPart)
                }
                readPos = (readPos + toRead) % capacity
                count -= toRead
                notFull.signalAll()
                return toRead
            }
            val err = failure
            if (err != null) {
                throw (err as? java.io.IOException) ?: java.io.IOException(err.message, err)
            }
            return -1
        }
    }

    fun markEof() {
        lock.withLock {
            eof = true
            notEmpty.signalAll()
            notFull.signalAll()
        }
    }

    fun fail(error: Throwable) {
        lock.withLock {
            failure = error
            notEmpty.signalAll()
            notFull.signalAll()
        }
    }

    fun close() {
        lock.withLock {
            closed = true
            count = 0
            readPos = 0
            writePos = 0
            notEmpty.signalAll()
            notFull.signalAll()
        }
    }
}
