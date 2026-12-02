package com.example

import com.example.service.AudioFrameAccumulator
import com.example.service.ByteRingBuffer
import com.example.service.IcyMetadataStripper
import com.example.service.StreamFrameCodec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import kotlin.concurrent.thread

class AudioFrameAccumulatorTest {

    // Builds a valid MPEG-1 Layer III 128kbps 44100Hz frame (417 bytes total)
    private fun makeMp3Frame(fillByte: Byte): ByteArray {
        val frame = ByteArray(417) { fillByte }
        frame[0] = 0xFF.toByte()
        frame[1] = 0xFB.toByte() // MPEG1, Layer III, no CRC
        frame[2] = 0x90.toByte() // 128 kbps (idx 9), 44100 Hz (idx 0), padding 0
        frame[3] = 0x00.toByte()
        return frame
    }

    // Builds a valid AAC-ADTS frame (256 bytes total)
    private fun makeAdtsFrame(fillByte: Byte, length: Int = 256): ByteArray {
        val frame = ByteArray(length) { fillByte }
        frame[0] = 0xFF.toByte()
        frame[1] = 0xF1.toByte() // Syncword + MPEG-4 + Layer 0 + no CRC
        frame[2] = 0x50.toByte() // AAC-LC + 44100Hz (idx 4)
        frame[3] = (0x80 or ((length shr 11) and 0x03)).toByte()
        frame[4] = ((length shr 3) and 0xFF).toByte()
        frame[5] = (((length and 0x07) shl 5) or 0x1F).toByte()
        frame[6] = 0xFC.toByte()
        return frame
    }

    @Test
    fun `discards torn trailing MP3 frame and splices cleanly on reconnect`() {
        val out = ByteArrayOutputStream()
        val f1 = makeMp3Frame(0x11)
        val f2 = makeMp3Frame(0x22)
        val torn = makeMp3Frame(0x33).copyOfRange(0, 180)

        val conn1 = AudioFrameAccumulator(isReconnect = false)
        val stream1 = f1 + f2 + torn
        conn1.feed(stream1, 0, stream1.size) { b, off, len -> out.write(b, off, len) }

        assertEquals(StreamFrameCodec.MP3, conn1.detectedCodec)
        assertEquals(417 * 2, out.size())

        // Reconnect begins mid-frame garbage + ID3v2 + two clean frames
        val garbage = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05)
        val id3 = byteArrayOf(0x49, 0x44, 0x33, 3, 0, 0, 0, 0, 0, 4, 9, 9, 9, 9) // 10 + 4 = 14 bytes
        val f3 = makeMp3Frame(0x44)
        val f4 = makeMp3Frame(0x55)
        val conn2 = AudioFrameAccumulator(initialCodec = conn1.detectedCodec, isReconnect = true)
        val stream2 = garbage + id3 + f3 + f4
        conn2.feed(stream2, 0, stream2.size) { b, off, len -> out.write(b, off, len) }

        val combined = out.toByteArray()
        assertEquals(417 * 4, combined.size)
        assertArrayEquals(f1 + f2 + f3 + f4, combined)
    }

    @Test
    fun `discards torn AAC ADTS bytes and aligns reconnect cleanly`() {
        val out = ByteArrayOutputStream()
        val a1 = makeAdtsFrame(0x21, 200)
        val a2 = makeAdtsFrame(0x22, 220)
        val torn = makeAdtsFrame(0x23, 240).copyOfRange(0, 99)

        val conn1 = AudioFrameAccumulator(isReconnect = false)
        val s1 = a1 + a2 + torn
        conn1.feed(s1, 0, s1.size) { b, off, len -> out.write(b, off, len) }
        assertEquals(StreamFrameCodec.AAC_ADTS, conn1.detectedCodec)
        assertEquals(200 + 220, out.size())

        val a3 = makeAdtsFrame(0x24, 180)
        val a4 = makeAdtsFrame(0x25, 210)
        val conn2 = AudioFrameAccumulator(initialCodec = conn1.detectedCodec, isReconnect = true)
        val s2 = byteArrayOf(0x55, 0x66, 0x77) + a3 + a4
        conn2.feed(s2, 0, s2.size) { b, off, len -> out.write(b, off, len) }

        assertArrayEquals(a1 + a2 + a3 + a4, out.toByteArray())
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
        // Feed in small fragmented chunks to exercise partial boundary crossing
        var pos = 0
        while (pos < wire.size) {
            val chunk = minOf(5, wire.size - pos)
            stripper.process(wire, pos, chunk) { b, off, len -> extracted.write(b, off, len) }
            pos += chunk
        }

        assertArrayEquals(audio1 + audio2 + audio3, extracted.toByteArray())
    }

    @Test
    fun `byte ring buffer handles concurrent wrap-around reads and writes accurately`() {
        val ring = ByteRingBuffer(capacity = 64)
        val expected = ByteArray(512) { (it % 127).toByte() }
        val actual = ByteArrayOutputStream()

        val writer = thread {
            var pos = 0
            while (pos < expected.size) {
                val n = minOf(19, expected.size - pos)
                assertTrue(ring.write(expected, pos, n))
                pos += n
            }
            ring.markEof()
        }

        val buf = ByteArray(11)
        while (true) {
            val r = ring.read(buf, 0, buf.size)
            if (r == -1) break
            actual.write(buf, 0, r)
        }
        writer.join(2_000)

        assertArrayEquals(expected, actual.toByteArray())
    }
}
