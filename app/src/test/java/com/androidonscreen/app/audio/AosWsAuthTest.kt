package com.androidonscreen.app.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM unit tests for the M4 audio-WS challenge/response auth (AosWsAuth).
 *
 * Covers the three properties the server relies on:
 *  - a correct client digest verifies
 *  - any wrong/tampered digest is rejected (including the "pre-auth mute
 *    command" case: only the exact nonce+password digest authenticates)
 *  - nonces are fresh, well-formed and unique
 * The digest vector below was cross-checked against node's crypto SHA-256.
 */
class AosWsAuthTest {

    // ---- digest known-answer -------------------------------------------------

    @Test
    fun `digest matches independent SHA-256 of nonce colon password`() {
        // node: crypto.createHash('sha256').update('nonce123:aos-test-123').digest('hex')
        assertEquals(
            "62351cf0ae3b69946780927e98b30bf5110207768c172ff37637cfa3ff205f0c",
            AosWsAuth.digest("nonce123", "aos-test-123")
        )
    }

    @Test
    fun `digest of empty nonce and empty password is SHA-256 of colon`() {
        assertEquals(
            "e7ac0786668e0ff0f02b62bd04f45ff636fd82db63b1104601c975dc005f3a67",
            AosWsAuth.digest("", "")
        )
    }

    @Test
    fun `digest is null fail-closed on null inputs`() {
        assertNull(AosWsAuth.digest(null, "pw"))
        assertNull(AosWsAuth.digest("nonce", null))
    }

    // ---- verify: the accepted and rejected cases ------------------------------

    @Test
    fun `correct digest verifies`() {
        val expected = AosWsAuth.digest("abc123", "aos-test-123")
        assertTrue(AosWsAuth.verify(expected, expected))
    }

    @Test
    fun `wrong password digest is rejected`() {
        val expected = AosWsAuth.digest("abc123", "aos-test-123")
        val wrong = AosWsAuth.digest("abc123", "wrong-password")
        assertFalse(AosWsAuth.verify(expected, wrong))
    }

    @Test
    fun `digest for a different nonce is rejected`() {
        val expected = AosWsAuth.digest("nonce-one", "pw")
        val otherNonce = AosWsAuth.digest("nonce-two", "pw")
        assertFalse(AosWsAuth.verify(expected, otherNonce))
    }

    @Test
    fun `pre-auth mute command cannot impersonate the auth answer`() {
        // The server only accepts {"cmd":"auth","digest":...}; anything else
        // pre-auth (e.g. {"cmd":"mute","on":true}) is rejected without touching
        // state. At the crypto level that means: no digest other than the exact
        // SHA-256(nonce + ':' + password) verifies — not even one computed over
        // the mute-command string itself.
        val expected = AosWsAuth.digest("deadbeef", "aos-test-123")
        val muteDigest = AosWsAuth.digest("deadbeef", "{\"cmd\":\"mute\",\"on\":true}")
        assertFalse(AosWsAuth.verify(expected, muteDigest))
        assertFalse(AosWsAuth.verify(expected, ""))
        assertFalse(AosWsAuth.verify(expected, "deadbeef"))
    }

    @Test
    fun `verify is forgiving of case and surrounding whitespace but nothing else`() {
        val expected = AosWsAuth.digest("abc123", "pw")
        assertTrue("uppercase hex must still verify", AosWsAuth.verify(expected, expected.uppercase()))
        assertTrue("padded digest must still verify", AosWsAuth.verify(expected, "  $expected  "))
        assertFalse("truncated digest must not verify", AosWsAuth.verify(expected, expected.take(63)))
        assertFalse("extended digest must not verify", AosWsAuth.verify(expected, expected + "00"))
    }

    @Test
    fun `verify is fail-closed on null or empty expected`() {
        assertFalse(AosWsAuth.verify(null, "anything"))
        assertFalse(AosWsAuth.verify("", "anything"))
        assertFalse(AosWsAuth.verify("anything", null))
    }

    // ---- nonces ---------------------------------------------------------------

    @Test
    fun `nonce is 32 lowercase hex chars`() {
        val nonce = AosWsAuth.newNonce()
        assertEquals(32, nonce.length)
        assertTrue("nonce must be lowercase hex", nonce.matches(Regex("^[0-9a-f]{32}$")))
    }

    @Test
    fun `nonces are unique across calls`() {
        val seen = HashSet<String>()
        repeat(1000) { assertTrue("nonce repeated!", seen.add(AosWsAuth.newNonce())) }
        assertNotEquals("two nonces should differ", AosWsAuth.newNonce(), AosWsAuth.newNonce())
    }

    @Test
    fun `full handshake simulation accepts only the right answer`() {
        // Mirrors the server loop: nonce -> client digest -> constant-time verify.
        val password = "aos-test-123"
        val nonce = AosWsAuth.newNonce()
        val honestClient = AosWsAuth.digest(nonce, password)
        val snoopingClient = AosWsAuth.digest(nonce, "password") // guessed wrong
        assertTrue(AosWsAuth.verify(AosWsAuth.digest(nonce, password), honestClient))
        assertFalse(AosWsAuth.verify(AosWsAuth.digest(nonce, password), snoopingClient))
        // and a stale answer from an older challenge must not replay
        assertFalse(AosWsAuth.verify(AosWsAuth.digest(nonce, password), AosWsAuth.digest("stale", password)))
    }
}