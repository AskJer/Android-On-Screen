package com.androidonscreen.app.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.Socket

/**
 * JVM unit tests for AosAudioWebSocketServer.broadcastToClientsLocked:
 * guards against ConcurrentModificationException when a dead socket is reaped
 * during a multi-client broadcast, and verifies surviving clients still receive
 * the frame and dead sockets are removed and closed once.
 */
class AosAudioBroadcastTest {

    private class FakeSocket(private val failOnWrite: Boolean = false) : Socket() {
        val written = ByteArrayOutputStream()
        var closedFlag = false

        override fun getOutputStream(): OutputStream = object : OutputStream() {
            override fun write(b: Int) {
                if (failOnWrite) throw IOException("simulated broken pipe")
                written.write(b)
            }

            override fun write(b: ByteArray, off: Int, len: Int) {
                if (failOnWrite) throw IOException("simulated broken pipe")
                written.write(b, off, len)
            }
        }

        override fun close() {
            closedFlag = true
        }
    }

    @Test
    fun `reaping a dead client in a multi-client list does not throw CME and delivers to survivors`() {
        val dead1 = FakeSocket(failOnWrite = true)
        val alive1 = FakeSocket()
        val dead2 = FakeSocket(failOnWrite = true)
        val alive2 = FakeSocket()
        val clients = mutableListOf<Socket>(dead1, alive1, dead2, alive2)
        val frame = byteArrayOf(0x82.toByte(), 0x04, 1, 2, 3, 4)

        val reaped = AosAudioWebSocketServer.broadcastToClientsLocked(clients, frame)

        assertNotNull(reaped)
        assertEquals(listOf(dead1, dead2), reaped)
        assertEquals(listOf(alive1, alive2), clients)
        assertTrue(dead1.closedFlag)
        assertTrue(dead2.closedFlag)
        assertArrayEquals(frame, alive1.written.toByteArray())
        assertArrayEquals(frame, alive2.written.toByteArray())
    }

    @Test
    fun `healthy multi-client broadcast returns null dead list`() {
        val alive1 = FakeSocket()
        val alive2 = FakeSocket()
        val clients = mutableListOf<Socket>(alive1, alive2)
        val frame = byteArrayOf(0x81.toByte(), 0x02, 'o'.code.toByte(), 'k'.code.toByte())

        val reaped = AosAudioWebSocketServer.broadcastToClientsLocked(clients, frame)

        assertNull(reaped)
        assertEquals(2, clients.size)
        assertArrayEquals(frame, alive1.written.toByteArray())
        assertArrayEquals(frame, alive2.written.toByteArray())
    }
}
