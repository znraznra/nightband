package com.example

import com.example.service.AudioFrameAccumulator
import com.example.service.ByteRingBuffer
import com.example.service.IcyMetadataStripper
import com.example.service.StreamFrameCodec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import kotlin.concurrent.thread

class AudioFrameAccumulatorTest {

    // Builds a valid MPEG-1 Layer III 128kbps 44100Hz frame (417 bytes total)
    private fun makeMp3Frame(fillByte: Byte, sampleRateBits: Int = 0x90): ByteArray {
        val frame = ByteArray(417) { fillByte }
        frame[0] = 0xFF.toByte()
        frame[1] = 0xFB.toByte() // MPEG1, Layer III, no CRC
        frame[2] = sampleRateBits.toByte() // default: 128 kbps (idx 9), 44100 Hz (idx 0), padding 0
        frame[3] = 0x00.toByte()
        return frame
    }

    // Builds a valid AAC-ADTS frame
    private fun makeAdtsFrame(
        fillByte: Byte,
        length: Int = 256,
        sampleFreqIdx: Int = 4 // 44100 Hz
    ): ByteArray {
        val frame = ByteArray(length) { fillByte }
        frame[0] = 0xFF.toByte()
        frame[1] = 0xF1.toByte() // Syncword + MPEG-4 + Layer 0 + no CRC
        frame[2] = (0x40 or ((sampleFreqIdx and 0x0F) shl 2)).toByte() // AAC-LC + sampleFreqIdx
        frame[3] = (0x80 or ((length shr 11) and 0x03)).toByte()
        frame[4] = ((length shr 3) and 0xFF).toByte()
        frame[5] = (((length and 0x07) shl 5) or 0x1F).toByte()
        frame[6] = 0xFC.toByte()
        return frame
    }

    @Test
    fun `discards torn trailing MP3 frame and splices cleanly on 4-frame reconnect`() {
        val out = ByteArrayOutputStream()
        val f1 = makeMp3Frame(0x11)
        val f2 = makeMp3Frame(0x22)
        val f3 = makeMp3Frame(0x33)
        val f4 = makeMp3Frame(0x44)
        val torn = makeMp3Frame(0x55).copyOfRange(0, 180)

        val conn1 = AudioFrameAccumulator(isReconnect = false)
        val stream1 = f1 + f2 + f3 + f4 + torn
        conn1.feed(stream1, 0, stream1.size) { b, off, len -> out.write(b, off, len) }

        assertEquals(StreamFrameCodec.MP3, conn1.detectedCodec)
        assertEquals(417 * 4, out.size())

        // Reconnect begins with mid-frame garbage + ID3v2 + 4 clean frames
        val garbage = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05)
        val id3 = byteArrayOf(0x49, 0x44, 0x33, 3, 0, 0, 0, 0, 0, 4, 9, 9, 9, 9) // 10 + 4 = 14 bytes
        val r1 = makeMp3Frame(0x61)
        val r2 = makeMp3Frame(0x62)
        val r3 = makeMp3Frame(0x63)
        val r4 = makeMp3Frame(0x64)
        val conn2 = AudioFrameAccumulator(initialCodec = conn1.detectedCodec, isReconnect = true)
        val stream2 = garbage + id3 + r1 + r2 + r3 + r4
        conn2.feed(stream2, 0, stream2.size) { b, off, len -> out.write(b, off, len) }

        val combined = out.toByteArray()
        assertEquals(417 * 8, combined.size)
        assertArrayEquals(f1 + f2 + f3 + f4 + r1 + r2 + r3 + r4, combined)
    }

    @Test
    fun `preserves AAC ADTS sync across chunk boundaries without skipping real frames`() {
        val out = ByteArrayOutputStream()
        val a1 = makeAdtsFrame(0x21, 200)
        val a2 = makeAdtsFrame(0x22, 220)
        val a3 = makeAdtsFrame(0x23, 210)
        val a4 = makeAdtsFrame(0x24, 190)

        // Put 3 garbage bytes + a1 + ONLY the first 5 bytes of a2 in the first chunk
        // so ADTS 7-byte header check on a2 returns NEED_MORE_BYTES.
        val garbage = byteArrayOf(0x55, 0x66, 0x77)
        val stream = garbage + a1 + a2 + a3 + a4
        val splitPoint = garbage.size + a1.size + 5

        val acc = AudioFrameAccumulator(initialCodec = StreamFrameCodec.AAC_ADTS, isReconnect = true)
        acc.feed(stream, 0, splitPoint) { b, off, len -> out.write(b, off, len) }
        assertFalse(acc.isSynced)
        assertEquals(0, out.size())

        acc.feed(stream, splitPoint, stream.size - splitPoint) { b, off, len -> out.write(b, off, len) }
        assertTrue(acc.isSynced)
        assertArrayEquals(a1 + a2 + a3 + a4, out.toByteArray())
    }

    @Test
    fun `rejects 2-frame false sync and mismatched sample rate frames`() {
        val out = ByteArrayOutputStream()
        // Fake 2-frame ADTS match followed by garbage, AND 2 mismatched sample-rate frames,
        // followed by 4 genuine 44.1 kHz ADTS frames.
        val falseA = makeAdtsFrame(0x10, length = 32, sampleFreqIdx = 4)
        val falseB = makeAdtsFrame(0x10, length = 32, sampleFreqIdx = 3) // mismatched 48kHz!
        val g1 = makeAdtsFrame(0x31, length = 128, sampleFreqIdx = 4)
        val g2 = makeAdtsFrame(0x32, length = 128, sampleFreqIdx = 4)
        val g3 = makeAdtsFrame(0x33, length = 128, sampleFreqIdx = 4)
        val g4 = makeAdtsFrame(0x34, length = 128, sampleFreqIdx = 4)

        val stream = falseA + falseB + g1 + g2 + g3 + g4
        val acc = AudioFrameAccumulator(initialCodec = StreamFrameCodec.AAC_ADTS, isReconnect = true)
        acc.feed(stream, 0, stream.size) { b, off, len -> out.write(b, off, len) }

        assertTrue(acc.isSynced)
        assertArrayEquals(g1 + g2 + g3 + g4, out.toByteArray())
    }

    @Test
    fun `skips inline ID3v2 tag mid-stream without losing sync`() {
        val out = ByteArrayOutputStream()
        val f1 = makeMp3Frame(0x11)
        val f2 = makeMp3Frame(0x22)
        val f3 = makeMp3Frame(0x33)
        val f4 = makeMp3Frame(0x44)
        // Inline ID3v2 containing false 0xFF 0xFB bytes inside tag body
        val inlineId3 = byteArrayOf(
            0x49, 0x44, 0x33, 3, 0, 0, 0, 0, 0, 6,
            0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00, 0x7F, 0x7E
        )
        val f5 = makeMp3Frame(0x55)

        val acc = AudioFrameAccumulator(initialCodec = StreamFrameCodec.MP3, isReconnect = true)
        val stream = f1 + f2 + f3 + f4 + inlineId3 + f5
        acc.feed(stream, 0, stream.size) { b, off, len -> out.write(b, off, len) }

        assertTrue(acc.isSynced)
        assertArrayEquals(f1 + f2 + f3 + f4 + f5, out.toByteArray())
    }

    @Test
    fun `icy metadata stripper removes interleaved metadata payload cleanly`() {
        val stripper = IcyMetadataStripper(metaIntervalBytes = 8)
        val audio1 = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val metaLenByte = byteArrayOf(1) // 16 bytes metadata
        val metaPayload = ByteArray(16) { 0x7F }
        val audio2 = byteArrayOf(9, 10, 11, 12, 13, 14, 15, 16)
        val zeroMeta = byteArrayOf(0)
        val audio3 = byteArrayOf(17, 18, 19)

        val wire = audio1 + metaLenByte + metaPayload + audio2 + zeroMeta + audio3
        val extracted = ByteArrayOutputStream()
        var pos = 0
        while (pos < wire.size) {
            val chunk = minOf(5, wire.size - pos)
            stripper.process(wire, pos, chunk) { b, off, len -> extracted.write(b, off, len) }
            pos += chunk
        }

        assertArrayEquals(audio1 + audio2 + audio3, extracted.toByteArray())
    }

    @Test
    fun `byte ring buffer handles multi-megabyte wrap-around reads and writes accurately`() {
        val ring = ByteRingBuffer(capacity = 4096)
        val expected = ByteArray(256 * 1024) { (it * 31 % 251).toByte() }
        val actual = ByteArrayOutputStream()

        val writer = thread {
            var pos = 0
            while (pos < expected.size) {
                val n = minOf(1531, expected.size - pos)
                assertTrue(ring.write(expected, pos, n))
                pos += n
            }
            ring.markEof()
        }

        val buf = ByteArray(977)
        while (true) {
            val r = ring.read(buf, 0, buf.size)
            if (r == -1) break
            actual.write(buf, 0, r)
        }
        writer.join(3_000)

        assertArrayEquals(expected, actual.toByteArray())
    }
}
