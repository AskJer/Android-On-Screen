package com.androidonscreen.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

/**
 * JVM unit tests for the M1 LAN-only peer policy.
 * Mirrors what the native fail-closed peer filter must enforce.
 */
class LanGuardTest {

    private fun cidrs(vararg pairs: Pair<String, Int>) =
        LanGuard.allowedCidrs(pairs.map { it.first }, pairs.map { it.second })

    // ---- allowedCidrs ---------------------------------------------------------------

    @Test
    fun `typical home LAN wifi address yields subnet CIDR plus fixed entries`() {
        val table = cidrs("192.168.0.164" to 24)
        assertTrue("must contain device subnet", table.contains("192.168.0.0/24"))
        assertTrue(table.containsAll(LanGuard.fixedCidrs()))
    }

    @Test
    fun `prefix 16 yields 16-bit CIDR`() {
        assertTrue(cidrs("10.1.2.3" to 16).contains("10.1.0.0/16"))
    }

    @Test
    fun `host bits are masked off`() {
        val table = cidrs("192.168.5.77" to 24)
        assertTrue(table.contains("192.168.5.0/24"))
        assertFalse("host address itself must not leak in as CIDR", table.contains("192.168.5.77/24"))
    }

    @Test
    fun `non-contiguous prefixes are skipped fail-closed`() {
        // prefix 8 + 16 with a gap in between is not representable; anything
        // outside 0..32 or garbage must simply not widen the table
        val table = cidrs("192.168.0.5" to 33, "192.168.0.5" to -1)
        assertFalse(table.any { it.startsWith("192.168.0") && it.endsWith("/24") == false && it != "192.168.0.0/24" })
        assertTrue(table.containsAll(LanGuard.fixedCidrs()))
    }

    @Test
    fun `ipv6 addresses do not contribute subnets but fixed v6 entries exist`() {
        val table = LanGuard.allowedCidrs(listOf("fe80::1"), listOf(64))
        assertFalse("a /64 subnet must not be added", table.contains("fe80::/64"))
        assertTrue(table.contains(LanGuard.CIDR_LINKLOCAL_V6))
        assertTrue(table.contains(LanGuard.CIDR_UNIQUELOCAL_V6))
        assertTrue(table.contains(LanGuard.CIDR_LOOPBACK_V6))
    }

    @Test
    fun `null and empty input still yields fixed entries only`() {
        assertTrue(LanGuard.allowedCidrs(null, null).containsAll(LanGuard.fixedCidrs()))
        assertTrue(LanGuard.allowedCidrs(emptyList(), emptyList()).containsAll(LanGuard.fixedCidrs()))
    }

    @Test
    fun `garbage entries are skipped fail-closed`() {
        val table = LanGuard.allowedCidrs(listOf("not-an-ip", null), listOf(24, 24))
        assertTrue(table.containsAll(LanGuard.fixedCidrs()))
        assertTrue(table.size == LanGuard.fixedCidrs().size)
    }

    // ---- isAllowed -----------------------------------------------------------------

    private val homeLan = cidrs("192.168.0.164" to 24)

    @Test
    fun `same-subnet peer is allowed`() {
        assertTrue(LanGuard.isAllowed("192.168.0.196", homeLan))
        assertTrue(LanGuard.isAllowed("192.168.0.1", homeLan))
    }

    @Test
    fun `other-subnet peer on same box is denied`() {
        assertFalse(LanGuard.isAllowed("192.168.1.5", homeLan))
        assertFalse(LanGuard.isAllowed("10.0.0.5", homeLan))
        assertFalse(LanGuard.isAllowed("172.16.0.1", homeLan))
    }

    @Test
    fun `public internet peer is denied`() {
        assertFalse(LanGuard.isAllowed("8.8.8.8", homeLan))
    }

    @Test
    fun `loopback always allowed`() {
        assertTrue(LanGuard.isAllowed("127.0.0.1", homeLan))
        assertTrue(LanGuard.isAllowed("127.0.0.1", LanGuard.fixedCidrs()))
        assertTrue(LanGuard.isAllowed("::1", LanGuard.fixedCidrs()))
    }

    @Test
    fun `ula and link-local v6 allowed`() {
        assertTrue(LanGuard.isAllowed("fd12:3456::1", LanGuard.fixedCidrs()))
        assertTrue(LanGuard.isAllowed("fe80::abcd", LanGuard.fixedCidrs()))
        assertFalse("global v6 not covered by fixed entries", LanGuard.isAllowed("2001:db8::1", LanGuard.fixedCidrs()))
    }

    @Test
    fun `fail closed on null or empty table and malformed input`() {
        assertFalse(LanGuard.isAllowed("192.168.0.196", null))
        assertFalse(LanGuard.isAllowed("192.168.0.196", emptyList()))
        assertFalse(LanGuard.isAllowed(null, homeLan))
        assertFalse(LanGuard.isAllowed("", homeLan))
        assertFalse(LanGuard.isAllowed("not-an-ip", homeLan))
        assertFalse(LanGuard.isAllowed("192.168.0.196", listOf("garbage")))
        assertFalse(LanGuard.isAllowed("192.168.0.196", listOf("192.168.0.0/33")))
        assertFalse(LanGuard.isAllowed("192.168.0.196", listOf("/24")))
    }

    @Test
    fun `cross-family never matches`() {
        assertFalse(LanGuard.cidrContains("192.168.0.0/24", InetAddress.getByName("::1")))
        assertFalse(LanGuard.cidrContains("::1/128", InetAddress.getByName("127.0.0.1")))
    }

    @Test
    fun `boundary prefixes`() {
        assertTrue(LanGuard.cidrContains("10.0.0.0/8", InetAddress.getByName("10.255.255.254")))
        assertFalse(LanGuard.cidrContains("10.0.0.0/8", InetAddress.getByName("11.0.0.1")))
        assertTrue(LanGuard.cidrContains("172.16.0.0/12", InetAddress.getByName("172.31.255.255")))
        assertFalse(LanGuard.cidrContains("172.16.0.0/12", InetAddress.getByName("172.32.0.1")))
        assertTrue(LanGuard.cidrContains("192.168.0.0/24", InetAddress.getByName("192.168.0.0")))
        assertTrue(LanGuard.cidrContains("192.168.0.0/24", InetAddress.getByName("192.168.0.255")))
        assertFalse(LanGuard.cidrContains("192.168.0.0/24", InetAddress.getByName("192.168.1.0")))
    }
}