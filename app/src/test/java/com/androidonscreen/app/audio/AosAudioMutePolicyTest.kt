package com.androidonscreen.app.audio

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM unit tests for the M5B phone-mute policy decision (AosAudio.computeDesiredMute).
 *
 * The regression these guard: a browser choosing "client" (manual mute ON) and
 * then vanishing must NOT leave the phone silenced — the last-client-disconnect
 * transition has to come out unmuted, and no state combination may mute without
 * both an active capture and at least one connected client.
 */
class AosAudioMutePolicyTest {

    private fun manual(on: Boolean?) = on // Boolean? passthrough for readability

    // ---- the stuck-mute regression --------------------------------------------

    @Test
    fun `manual client mode mutes while the session is live`() {
        // browser picked "client": phone silenced, browser plays
        assertTrue(AosAudio.computeDesiredMute(manual(true), true, true, 1))
    }

    @Test
    fun `last client disconnecting unmutes even with a manual override set`() {
        // the stale override must not strand the phone silent (C6 regression)
        assertFalse(AosAudio.computeDesiredMute(manual(true), true, true, 0))
    }

    @Test
    fun `capture stopping unmutes even with a manual override set`() {
        assertFalse(AosAudio.computeDesiredMute(manual(true), true, false, 1))
    }

    // ---- automatic policy -------------------------------------------------------

    @Test
    fun `no override follows the preference while capturing with clients`() {
        assertTrue(AosAudio.computeDesiredMute(manual(null), true, true, 1))
        assertFalse(AosAudio.computeDesiredMute(manual(null), false, true, 1))
    }

    @Test
    fun `no override never mutes without clients or capture`() {
        assertFalse(AosAudio.computeDesiredMute(manual(null), true, true, 0))
        assertFalse(AosAudio.computeDesiredMute(manual(null), true, false, 1))
        assertFalse(AosAudio.computeDesiredMute(manual(null), true, false, 0))
    }

    // ---- manual override both directions ----------------------------------------

    @Test
    fun `manual phone mode un-mutes while everything else is live`() {
        // browser picked "phone": device plays, browser silent
        assertFalse(AosAudio.computeDesiredMute(manual(false), true, true, 1))
    }

    @Test
    fun `manual mute mode silences while everything else is live`() {
        assertTrue(AosAudio.computeDesiredMute(manual(true), false, true, 2))
    }

    @Test
    fun `preference is irrelevant once a manual override exists`() {
        assertTrue(AosAudio.computeDesiredMute(manual(true), false, true, 1))
        assertFalse(AosAudio.computeDesiredMute(manual(false), true, true, 1))
    }

    // ---- full session transition walk -------------------------------------------

    @Test
    fun `client session walk ends unmuted`() {
        // join (auto, pref on) -> browser picks "client" -> browser leaves
        assertTrue(AosAudio.computeDesiredMute(manual(null), true, true, 1))
        assertTrue(AosAudio.computeDesiredMute(manual(true), true, true, 1))
        assertFalse("phone must be audible again after the last client leaves",
            AosAudio.computeDesiredMute(manual(null), true, true, 0))
        // note: updateMutePolicy clears the override at count==0, so the next
        // session starts from the preference — which is what the last line asserts.
    }
}