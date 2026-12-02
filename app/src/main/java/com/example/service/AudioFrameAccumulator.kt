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
 * torn leading fragment or ID3v2 header on the new socket is skipped and the new socket
 * locks onto [requiredSyncFrames] consecutive parameter-identical audio frames before emitting.
 */
internal class AudioFrameAccumulator(
    initialCodec: StreamFrameCodec = StreamFrameCodec.UNKNOWN,
    private val isReconnect: Boolean = false,
    private val maxProbeBytes: Int = 24 * 1024,
    private val requiredSyncFrames: Int = DEFAULT_REQUIRED_SYNC_FRAMES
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
    private var lockedSignature = NO_SIGNATURE

    fun feed(data: ByteArray, offset: Int, length: Int, emit: (ByteArray, Int, Int) -> Unit) {
        if (length <= 0) return
        if (bypassPassthrough) {
            emit(data, offset, length)
            return
        }

        var srcPos = offset
        var srcLen = length

        // Skip any remaining ID3v2 tag bytes on reconnect (or inline ID3 metadata)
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

                when (val sync = findConsecutiveFrameSync(cursor)) {
                    is SyncResult.Matched -> {
                        cursor = sync.offset
                        detectedCodec = sync.codec
                        lockedSignature = sync.signature
                        isSynced = true
                        totalFedWithoutSync = 0
                    }
                    is SyncResult.NeedMoreBytes -> {
                        // Hold from the candidate sync offset without skipping past a valid frame
                        // just because the lookahead ran off the end of the current socket read.
                        if (sync.holdOffset > cursor) {
                            totalFedWithoutSync += (sync.holdOffset - cursor)
                            cursor = sync.holdOffset
                        }
                        if (totalFedWithoutSync >= maxProbeBytes) {
                            bypassPassthrough = true
                            emit(buf, cursor, size - cursor)
                            cursor = size
                        }
                        break
                    }
                    is SyncResult.NoCandidate -> {
                        val unparsed = size - cursor
                        totalFedWithoutSync += unparsed
                        if (totalFedWithoutSync >= maxProbeBytes) {
                            bypassPassthrough = true
                            emit(buf, cursor, unparsed)
                            cursor = size
                            break
                        }
                        // Retain trailing bytes for header overlap across chunk boundaries without dropping unprobed data
                        val keepTail = minOf(unparsed, 16)
                        cursor = size - keepTail
                        totalFedWithoutSync -= keepTail
                        break
                    }
                }
            }

            // Now synced: emit complete valid frames one by one
            val frame = parseFrameInfo(buf, cursor, size, detectedCodec)
            when {
                frame.size > 0 && cursor + frame.size <= size -> {
                    if (lockedSignature == NO_SIGNATURE || frame.signature == lockedSignature) {
                        emit(buf, cursor, frame.size)
                        cursor += frame.size
                    } else {
                        // Sample rate / version / channel layout jumped mid-stream (false lock or stream change)
                        isSynced = false
                        lockedSignature = NO_SIGNATURE
                        cursor++
                    }
                }
                frame.size > 0 || frame.size == NEED_MORE_BYTES -> {
                    break
                }
                else -> {
                    // Check for inline ID3v2 tag (common for timed stream metadata) before breaking sync
                    val inlineId3 = parseId3v2TotalSize(buf, cursor, size)
                    if (inlineId3 > 0) {
                        if (cursor + inlineId3 <= size) {
                            cursor += inlineId3
                        } else {
                            id3SkipRemaining = (cursor + inlineId3) - size
                            cursor = size
                            break
                        }
                    } else if (inlineId3 == NEED_MORE_BYTES) {
                        break
                    } else {
                        isSynced = false
                        lockedSignature = NO_SIGNATURE
                        cursor++
                    }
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

    private sealed interface SyncResult {
        data class Matched(
            val offset: Int,
            val codec: StreamFrameCodec,
            val signature: Int
        ) : SyncResult

        data class NeedMoreBytes(val holdOffset: Int) : SyncResult
        data object NoCandidate : SyncResult
    }

    private fun findConsecutiveFrameSync(start: Int): SyncResult {
        val tryCodecs = when (detectedCodec) {
            StreamFrameCodec.MP3 -> arrayOf(StreamFrameCodec.MP3)
            StreamFrameCodec.AAC_ADTS -> arrayOf(StreamFrameCodec.AAC_ADTS)
            StreamFrameCodec.UNKNOWN -> arrayOf(StreamFrameCodec.MP3, StreamFrameCodec.AAC_ADTS)
        }
        val targetFrames = requiredSyncFrames.coerceAtLeast(2)

        var i = start
        while (i < size) {
            if (size - i < 4) {
                return SyncResult.NeedMoreBytes(holdOffset = i)
            }
            if ((buf[i].toInt() and 0xFF) == 0xFF) {
                var needsMoreDataForCandidate = false
                for (codec in tryCodecs) {
                    val first = parseFrameInfo(buf, i, size, codec)
                    if (first.size == NEED_MORE_BYTES) {
                        needsMoreDataForCandidate = true
                        continue
                    }
                    if (first.size <= 0) continue

                    var pos = i + first.size
                    var matchedCount = 1
                    var chainValid = true
                    var chainNeedMore = false

                    while (matchedCount < targetFrames) {
                        if (pos >= size) {
                            chainNeedMore = true
                            break
                        }
                        val next = parseFrameInfo(buf, pos, size, codec)
                        if (next.size == NEED_MORE_BYTES) {
                            chainNeedMore = true
                            break
                        }
                        if (next.size <= 0 || next.signature != first.signature) {
                            chainValid = false
                            break
                        }
                        pos += next.size
                        matchedCount++
                    }

                    if (chainValid && matchedCount >= targetFrames) {
                        return SyncResult.Matched(
                            offset = i,
                            codec = codec,
                            signature = first.signature
                        )
                    }
                    if (chainNeedMore) {
                        needsMoreDataForCandidate = true
                    }
                }
                if (needsMoreDataForCandidate) {
                    return SyncResult.NeedMoreBytes(holdOffset = i)
                }
            }
            i++
        }
        return SyncResult.NoCandidate
    }

    internal companion object {
        const val DEFAULT_REQUIRED_SYNC_FRAMES = 4
        private const val NEED_MORE_BYTES = -2
        private const val INVALID_FRAME = -1
        private const val NO_SIGNATURE = -1

        private val MPEG1_L1_BITRATES = intArrayOf(0, 32, 64, 96, 128, 160, 192, 224, 256, 288, 320, 352, 384, 416, 448)
        private val MPEG1_L2_BITRATES = intArrayOf(0, 32, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384)
        private val MPEG1_L3_BITRATES = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)
        private val MPEG2_L1_BITRATES = intArrayOf(0, 32, 48, 56, 64, 80, 96, 112, 128, 144, 160, 176, 192, 224, 256)
        private val MPEG2_L23_BITRATES = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160)

        private val MPEG1_SAMPLE_RATES = intArrayOf(44100, 48000, 32000)
        private val MPEG2_SAMPLE_RATES = intArrayOf(22050, 24000, 16000)
        private val MPEG25_SAMPLE_RATES = intArrayOf(11025, 12000, 8000)

        internal data class FrameInfo(val size: Int, val signature: Int)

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
        ): Int = parseFrameInfo(data, offset, limit, codec).size

        internal fun parseFrameInfo(
            data: ByteArray,
            offset: Int,
            limit: Int,
            codec: StreamFrameCodec
        ): FrameInfo {
            return when (codec) {
                StreamFrameCodec.MP3 -> parseMp3FrameInfo(data, offset, limit)
                StreamFrameCodec.AAC_ADTS -> parseAdtsFrameInfo(data, offset, limit)
                StreamFrameCodec.UNKNOWN -> FrameInfo(INVALID_FRAME, NO_SIGNATURE)
            }
        }

        fun parseMp3FrameSize(data: ByteArray, offset: Int, limit: Int): Int =
            parseMp3FrameInfo(data, offset, limit).size

        private fun parseMp3FrameInfo(data: ByteArray, offset: Int, limit: Int): FrameInfo {
            if (limit - offset < 4) return FrameInfo(NEED_MORE_BYTES, NO_SIGNATURE)
            val b0 = data[offset].toInt() and 0xFF
            val b1 = data[offset + 1].toInt() and 0xFF
            if (b0 != 0xFF || (b1 and 0xE0) != 0xE0) return FrameInfo(INVALID_FRAME, NO_SIGNATURE)

            val versionId = (b1 ushr 3) and 0x03
            val layer = (b1 ushr 1) and 0x03
            if (versionId == 1 || layer == 0) return FrameInfo(INVALID_FRAME, NO_SIGNATURE)

            val b2 = data[offset + 2].toInt() and 0xFF
            val bitrateIdx = (b2 ushr 4) and 0x0F
            val sampleRateIdx = (b2 ushr 2) and 0x03
            val padding = (b2 ushr 1) and 0x01
            if (bitrateIdx !in 1..14 || sampleRateIdx !in 0..2) {
                return FrameInfo(INVALID_FRAME, NO_SIGNATURE)
            }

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
            if (size !in 24..4096) return FrameInfo(INVALID_FRAME, NO_SIGNATURE)
            val sig = (versionId shl 4) or (layer shl 2) or sampleRateIdx
            return FrameInfo(size, sig)
        }

        fun parseAdtsFrameSize(data: ByteArray, offset: Int, limit: Int): Int =
            parseAdtsFrameInfo(data, offset, limit).size

        private fun parseAdtsFrameInfo(data: ByteArray, offset: Int, limit: Int): FrameInfo {
            if (limit - offset < 7) return FrameInfo(NEED_MORE_BYTES, NO_SIGNATURE)
            val b0 = data[offset].toInt() and 0xFF
            val b1 = data[offset + 1].toInt() and 0xFF
            if (b0 != 0xFF || (b1 and 0xF6) != 0xF0) return FrameInfo(INVALID_FRAME, NO_SIGNATURE)

            val mpegId = (b1 ushr 3) and 0x01
            val protectionAbsent = b1 and 0x01
            val minHeader = if (protectionAbsent == 0) 9 else 7

            val b2 = data[offset + 2].toInt() and 0xFF
            val profile = (b2 ushr 6) and 0x03
            val sampleFreqIdx = (b2 ushr 2) and 0x0F
            // Valid ADTS sampling frequency indices are 0..11; 12..15 are reserved/escape
            if (sampleFreqIdx > 11) return FrameInfo(INVALID_FRAME, NO_SIGNATURE)

            val b3 = data[offset + 3].toInt() and 0xFF
            val b4 = data[offset + 4].toInt() and 0xFF
            val b5 = data[offset + 5].toInt() and 0xFF

            val channelCfg = ((b2 and 0x01) shl 2) or ((b3 ushr 6) and 0x03)
            val frameLen = ((b3 and 0x03) shl 11) or (b4 shl 3) or ((b5 and 0xE0) ushr 5)
            if (frameLen !in minHeader..8192) return FrameInfo(INVALID_FRAME, NO_SIGNATURE)

            val sig = (mpegId shl 9) or (profile shl 7) or (sampleFreqIdx shl 3) or channelCfg
            return FrameInfo(frameLen, sig)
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
