/*
 * Android-On-Screen — audio WS authentication helpers (M4 hardening).
 *
 * Copyright (C) 2024-2025 Android-On-Screen contributors
 * SPDX-License-Identifier: GPL-2.0-only
 *
 * Challenge/response against the VNC password:
 *  1. after the WebSocket upgrade the server sends
 *     {"type":"auth_required","nonce":"<32 lowercase hex chars>"}
 *  2. the client replies
 *     {"cmd":"auth","digest":"<lowercase hex SHA-256(nonce + ':' + password)>"}
 *  3. the server verifies with a constant-time compare (MessageDigest.isEqual).
 *
 * Deliberately pure Java — no Android dependencies — so the JVM unit tests can
 * exercise the exact crypto the on-device server uses.
 */
package com.androidonscreen.app.audio;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;

public final class AosWsAuth {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private AosWsAuth() {}

    /** Fresh 128-bit nonce rendered as 32 lowercase hex chars. */
    public static String newNonce() {
        byte[] bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        return toHex(bytes);
    }

    /**
     * The digest a correct client sends for {@code nonce}: lowercase hex of
     * SHA-256(nonce + ':' + password), UTF-8. null if either input is null
     * (fail closed) — SHA-256 itself is mandated in every JVM.
     */
    public static String digest(String nonce, String password) {
        if (nonce == null || password == null) return null;
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            return toHex(sha.digest((nonce + ":" + password).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Constant-time verification of a client-provided digest against the
     * expected one. The client value is trimmed + lowercased first (browsers
     * and our test client send lowercase, but be forgiving); the compare
     * itself is MessageDigest.isEqual, so no timing oracle is leaked.
     */
    public static boolean verify(String expectedDigest, String providedDigest) {
        if (expectedDigest == null || providedDigest == null) return false;
        byte[] expected = expectedDigest.getBytes(StandardCharsets.UTF_8);
        byte[] provided = providedDigest.trim().toLowerCase().getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expected, provided);
    }

    private static String toHex(byte[] bytes) {
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            out[i * 2] = HEX[(bytes[i] >> 4) & 0x0F];
            out[i * 2 + 1] = HEX[bytes[i] & 0x0F];
        }
        return new String(out);
    }
}