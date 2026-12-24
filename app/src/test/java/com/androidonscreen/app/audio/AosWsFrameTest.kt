package com.androidonscreen.app.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM unit tests for the M5A WebSocket frame codec (AosWsFrame).
 * The codec is pure Java (no Android deps) so it runs on the host JVM.
 */
class AosWsFrameTest {

    private val mask = byteArrayOf(0x01, 0x02, 0x03, 0x04)

    // ---- acceptToken (RFC 6455 §1.3 canonical example) ------------------------

    @Test
    fun `acceptToken matches RFC 6455 spec example`() {
        // From RFC 6455 §1.3: key "dGhlIHNhbXBsZSBub25jZQ==" -> "s3pPLMBiTxaQ9kYGzzhZRbK+xOo="
        assertEquals("s3pPLMBiTxaQ9kYGzzhZRbK+xOo=", AosWsFrame.acceptToken("dGhlIHNhbXBsZSBub25jZQ=="))
    }

    // ---- client frame decode ---------------------------------------------------

    @Test
    fun `round-trip short masked client frame`() {
        val payload = "ping".toByteArray()
        val frame = AosWsFrame.encodeClientFrame(AosWsFrame.OP_PING, payload, mask)
        val parsed = AosWsFrame.decodeClientFrame(frame, 0, frame.size)
        assertTrue("frame should parse", parsed != null)
        parsed!!
        assertEquals(AosWsFrame.OP_PING, parsed.opcode)
        assertTrue(parsed.fin)
        assertArrayEquals(payload, parsed.payload)
        assertEquals(frame.size, parsed.consumed)
    }

    @Test
    fun `round-trip extended 16-bit length client frame`() {
        // PCM chunks are ~3840 bytes — exercises the 126 extended-length path
        val payload = ByteArray(3840) { (it % 251).toByte() }
        val frame = AosWsFrame.encodeClientFrame(AosWsFrame.OP_BINARY, payload, mask)
        val parsed = AosWsFrame.decodeClientFrame(frame, 0, frame.size)
        assertTrue(parsed != null)
        assertArrayEquals(payload, parsed!!.payload)
        assertEquals(frame.size, parsed.consumed)
    }

    @Test
    fun `incomplete frame returns null instead of garbage`() {
        val payload = ByteArray(300)
        val frame = AosWsFrame.encodeClientFrame(AosWsFrame.OP_BINARY, payload, mask)
        // feed one byte at a time; only the final full buffer may parse
        for (i in 1 until frame.size) {
            assertNull("must not parse at $i/${frame.size} bytes",
                AosWsFrame.decodeClientFrame(frame, 0, i))
        }
        val parsed = AosWsFrame.decodeClientFrame(frame, 0, frame.size)
        assertTrue("must parse when complete", parsed != null)
        assertEquals(300, parsed!!.payload.size)
    }

    @Test
    fun `unmasked client frame is rejected per RFC`() {
        // build an unmasked frame by hand: FIN+TEXT, len 2, "hi"
        val bad = byteArrayOf(0x81.toByte(), 0x02, 104, 105) // FIN+TEXT, len 2, "hi" (unmasked)
        val thrown = try {
            AosWsFrame.decodeClientFrame(bad, 0, bad.size)
            null
        } catch (e: IllegalArgumentException) {
            e
        }
        assertTrue("unmasked client frame must be rejected", thrown is IllegalArgumentException)
    }

    @Test
    fun `mask is stripped correctly with repeating pattern`() {
        // 9 bytes exercises mask index wrap (i & 3)
        val payload = ByteArray(9) { (0x40 + it).toByte() }
        val frame = AosWsFrame.encodeClientFrame(AosWsFrame.OP_TEXT, payload, mask)
        val parsed = AosWsFrame.decodeClientFrame(frame, 0, frame.size)!!
        assertArrayEquals(payload, parsed.payload)
    }

    // ---- server frame encode ----------------------------------------------------

    @Test
    fun `server text frame uses short length encoding`() {
        val payload = "{\"supported\":true}".toByteArray()
        val frame = AosWsFrame.encodeServerFrame(AosWsFrame.OP_TEXT, payload)
        assertEquals(0x81.toByte(), frame[0])          // FIN + text
        assertEquals(payload.size.toByte(), frame[1])  // no mask bit, short len
        assertArrayEquals(payload, frame.copyOfRange(2, frame.size))
    }

    @Test
    fun `server binary frame with 16-bit length is parseable by client-side reader`() {
        val payload = ByteArray(1000) { it.toByte() }
        val frame = AosWsFrame.encodeServerFrame(AosWsFrame.OP_BINARY, payload, 10, 990)
        assertEquals(0x82.toByte(), frame[0])
        assertEquals(126.toByte(), frame[1])           // extended length marker
        assertEquals(990, ((frame[2].toInt() shl 8) or (frame[3].toInt() and 0xFF)))
        assertArrayEquals(payload.copyOfRange(10, 1000), frame.copyOfRange(4, frame.size))
    }

    @Test
    fun `server frame partial payload slice respects offsets`() {
        val big = ByteArray(5) { it.toByte() }
        val frame = AosWsFrame.encodeServerFrame(AosWsFrame.OP_BINARY, big, 2, 2)
        assertEquals(2, frame.size - 2)
        assertArrayEquals(byteArrayOf(2, 3), frame.copyOfRange(2, 4))
    }
}