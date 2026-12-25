/*
 * Android-On-Screen — on-device connection event log (M2 / R3).
 *
 * A small, thread-safe, fixed-capacity ring buffer of notable connection
 * events (client connected, client disconnected, peer blocked by the
 * LAN-only peer filter). The MainActivity polls this via the existing
 * ACTION_GET_CLIENTS broadcast (EXTRA_EVENTS) and renders it on screen so
 * the device user can always see who connected and who was refused.
 *
 * Logging is deliberately java.util.logging-free and android.util.Log-free
 * on the hot path so this class stays unit-testable on a plain JVM; the
 * callers (MainService / native hook) do their own logcat logging.
 *
 * This program is free software: you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 2 as published
 * by the Free Software Foundation. See the COPYING file at the repository
 * root, or <https://www.gnu.org/licenses/old-licenses/gpl-2.0.html>.
 */

package com.androidonscreen.app.server

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Ring buffer of connection events. Newest entries are stored at the head.
 * All methods are safe to call from any thread (the native peer-filter
 * callback runs on a libvncserver listener thread, connected/disconnected
 * callbacks on the rfb service threads).
 */
object AosEventLog {

    /** Maximum number of entries retained. */
    const val MAX_ENTRIES = 200

    /** Maximum number of entries shipped to the UI over the broadcast. */
    const val TRANSPORT_MAX_ENTRIES = 50

    private val json = Json { explicitNulls = false }

    private val lock = Any()
    private val entries = ArrayDeque<Event>()

    /** Event kinds shown in the on-device log. */
    enum class Type {
        CONNECT, DISCONNECT, BLOCK
    }

    @Serializable
    class Event(
        val ts: Long,        // epoch millis
        val type: String,    // Type.name
        val message: String
    )

    /**
     * Append one event. [message] should be short and human readable,
     * e.g. "192.168.0.196" for a connect, "10.0.0.5 refused (rfb: not on LAN)" for a block.
     */
    @JvmStatic
    @JvmOverloads
    fun add(type: Type, message: String, ts: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            entries.addFirst(Event(ts, type.name, message))
            while (entries.size > MAX_ENTRIES) {
                entries.removeLast()
            }
        }
    }

    /** Snapshot, newest first. */
    @JvmStatic
    fun snapshot(): List<Event> = synchronized(lock) { entries.toList() }

    /** Snapshot capped for transport over the ACTION_GET_CLIENTS broadcast. */
    @JvmStatic
    fun snapshotForTransport(): List<Event> = synchronized(lock) {
        entries.take(TRANSPORT_MAX_ENTRIES).toList()
    }

    /** JSON encoding of [snapshotForTransport], newest first. */
    @JvmStatic
    fun toJsonForTransport(): String = json.encodeToString(snapshotForTransport())

    /**
     * Decode a transport JSON array (as shipped in EXTRA_EVENTS). Returns an
     * empty list for null/blank/malformed input — the event log must never
     * break the client-list polling loop it piggy-backs on.
     */
    @JvmStatic
    fun parseForTransport(jsonStr: String?): List<Event> {
        if (jsonStr.isNullOrBlank()) return emptyList()
        return try {
            json.decodeFromString(jsonStr)
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** Drop everything (used by unit tests and server (re)start). */
    @JvmStatic
    fun clear() {
        synchronized(lock) {
            entries.clear()
        }
    }
}