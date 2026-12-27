package com.androidonscreen.app.audio

import com.androidonscreen.app.LanGuard
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM unit tests for the M4/C2 audio-WS peer filter: the server denies every
 * peer via LanGuard.isAllowed(barePeerIp, table) right after accept(), with a
 * null table meaning fail-closed deny-all. These pin the semantics the audio
 * path depends on, using the same table builder (LanGuard.allowedCidrs) that
 * MainService feeds both the native VNC filter and the audio WS server.
 */
class AosAudioPeerFilterTest {

    /** Table as MainService.buildLanCidrs would produce for WiFi 192.168.0.64/24. */
    private fun homeLanTable() =
        LanGuard.allowedCidrs(listOf("192.168.0.64"), listOf(24))

    @Test
    fun `peer on the wifi subnet is allowed`() {
        assertTrue(LanGuard.isAllowed("192.168.0.100", homeLanTable()))
        assertTrue(LanGuard.isAllowed("192.168.0.64", homeLanTable())) // the device itself
    }

    @Test
    fun `peer off the lan is denied`() {
        assertFalse(LanGuard.isAllowed("8.8.8.8", homeLanTable()))
        assertFalse(LanGuard.isAllowed("192.168.1.100", homeLanTable())) // neighbouring subnet
        assertFalse(LanGuard.isAllowed("10.0.0.5", homeLanTable()))
    }

    @Test
    fun `loopback peers are allowed by the fixed entries`() {
        assertTrue(LanGuard.isAllowed("127.0.0.1", homeLanTable()))
        assertTrue(LanGuard.isAllowed("::1", homeLanTable()))
    }

    @Test
    fun `null table denies everything fail-closed`() {
        // AosAudioWebSocketServer starts with mPeerCidrs == null until the
        // facade pushes a table: every peer must be denied until then.
        assertFalse(LanGuard.isAllowed("192.168.0.100", null))
        assertFalse(LanGuard.isAllowed("127.0.0.1", null))
    }

    @Test
    fun `empty table denies everything fail-closed`() {
        assertFalse(LanGuard.isAllowed("192.168.0.100", emptyList()))
    }

    @Test
    fun `malformed or missing peer address is denied`() {
        val table = homeLanTable()
        assertFalse(LanGuard.isAllowed(null, table))
        assertFalse(LanGuard.isAllowed("", table))
        assertFalse(LanGuard.isAllowed("   ", table))
        assertFalse(LanGuard.isAllowed("not-an-ip", table))
    }

    @Test
    fun `peer address must be the bare ip not host colon port`() {
        // The server passes Socket.getInetAddress().getHostAddress() — a bare
        // IP. Anything port-decorated must not sneak through the filter.
        val table = homeLanTable()
        assertFalse(LanGuard.isAllowed("192.168.0.100:5901", table))
        assertFalse(LanGuard.isAllowed("/192.168.0.100:5901", table))
    }
}