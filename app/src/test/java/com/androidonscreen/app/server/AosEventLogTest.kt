/*
 * Android-On-Screen — unit tests for the on-device connection event log (M2).
 *
 * GPL-2.0-only, see the COPYING file at the repository root.
 */

package com.androidonscreen.app.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AosEventLogTest {

    @Before
    fun setUp() {
        AosEventLog.clear()
    }

    @Test
    fun emptyLogSerializesToEmptyJsonArray() {
        assertEquals("[]", AosEventLog.toJsonForTransport())
        assertEquals(emptyList<Any>(), AosEventLog.parseForTransport(AosEventLog.toJsonForTransport()))
    }

    @Test
    fun eventsAreStoredNewestFirst() {
        AosEventLog.add(AosEventLog.Type.CONNECT, "192.168.0.196")
        AosEventLog.add(AosEventLog.Type.DISCONNECT, "192.168.0.196")
        AosEventLog.add(AosEventLog.Type.BLOCK, "10.0.0.5 refused (rfb: not on LAN)")

        val snapshot = AosEventLog.snapshot()
        assertEquals(3, snapshot.size)
        assertEquals("BLOCK", snapshot[0].type)
        assertEquals("DISCONNECT", snapshot[1].type)
        assertEquals("CONNECT", snapshot[2].type)
    }

    @Test
    fun ringBufferCapsAtMaxEntriesAndDropsOldest() {
        for (i in 0 until AosEventLog.MAX_ENTRIES + 37) {
            AosEventLog.add(AosEventLog.Type.CONNECT, "host-$i")
        }
        val snapshot = AosEventLog.snapshot()
        assertEquals(AosEventLog.MAX_ENTRIES, snapshot.size)
        // newest entry is at the head, oldest kept is the (37+1)-th inserted
        assertEquals("host-${AosEventLog.MAX_ENTRIES + 36}", snapshot[0].message)
        assertEquals("host-37", snapshot[AosEventLog.MAX_ENTRIES - 1].message)
    }

    @Test
    fun transportSnapshotIsCapped() {
        for (i in 0 until AosEventLog.MAX_ENTRIES) {
            AosEventLog.add(AosEventLog.Type.CONNECT, "host-$i")
        }
        val transport = AosEventLog.parseForTransport(AosEventLog.toJsonForTransport())
        assertEquals(AosEventLog.TRANSPORT_MAX_ENTRIES, transport.size)
        assertEquals("host-${AosEventLog.MAX_ENTRIES - 1}", transport[0].message)
    }

    @Test
    fun roundTripPreservesFields() {
        AosEventLog.add(AosEventLog.Type.BLOCK, "10.9.8.7 refused (http: not on LAN)", ts = 1735088400000L)
        val parsed = AosEventLog.parseForTransport(AosEventLog.toJsonForTransport())
        assertEquals(1, parsed.size)
        assertEquals("BLOCK", parsed[0].type)
        assertEquals("10.9.8.7 refused (http: not on LAN)", parsed[0].message)
        assertEquals(1735088400000L, parsed[0].ts)
    }

    @Test
    fun parseToleratesGarbage() {
        assertTrue(AosEventLog.parseForTransport(null).isEmpty())
        assertTrue(AosEventLog.parseForTransport("").isEmpty())
        assertTrue(AosEventLog.parseForTransport("not json at all").isEmpty())
        assertTrue(AosEventLog.parseForTransport("{\"wrong\":\"shape\"}").isEmpty())
    }

    @Test
    fun clearEmptiesLog() {
        AosEventLog.add(AosEventLog.Type.CONNECT, "192.168.0.1")
        AosEventLog.clear()
        assertEquals("[]", AosEventLog.toJsonForTransport())
    }
}