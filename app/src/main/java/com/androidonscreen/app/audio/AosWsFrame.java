/*
 * Android-On-Screen — minimal RFC 6455 WebSocket frame codec (M5A audio channel).
 *
 * Copyright (C) 2024-2025 Android-On-Screen contributors
 * SPDX-License-Identifier: GPL-2.0-only
 *
 * Pure byte-array framing/deframing with no I/O and no Android dependencies,
 * so it is unit-testable on the JVM. Only the subset needed by the audio
 * channel is implemented:
 *  - server -> client frames: unmasked, no extensions, opcodes text/binary/ping/pong/close
 *  - client -> server frames: masked (per RFC), control frames handled
 * Large (>125 byte) and 64-bit lengths use the standard extended length encodings.
 */
package com.androidonscreen.app.audio;

import java.io.ByteArrayOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.nio.charset.StandardCharsets;

public final class AosWsFrame {

    public static final int OP_CONTINUATION = 0x0;
    public static final int OP_TEXT = 0x1;
    public static final int OP_BINARY = 0x2;
    public static final int OP_CLOSE = 0x8;
    public static final int OP_PING = 0x9;
    public static final int OP_PONG = 0xA;

    public static final String GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";

    private static final char[] B64 =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();

    /**
     * Minimal RFC 4648 base64 encoder. java.util.Base64 is API 26+ only and
     * android.util.Base64 would break JVM unit tests, so we keep this class
     * dependency-free with a hand-rolled encoder (only the accept token needs it).
     */
    private static String base64Encode(byte[] data) {
        StringBuilder sb = new StringBuilder(((data.length + 2) / 3) * 4);
        int i = 0;
        for (; i + 3 <= data.length; i += 3) {
            int n = ((data[i] & 0xFF) << 16) | ((data[i + 1] & 0xFF) << 8) | (data[i + 2] & 0xFF);
            sb.append(B64[(n >>> 18) & 63]).append(B64[(n >>> 12) & 63])
                    .append(B64[(n >>> 6) & 63]).append(B64[n & 63]);
        }
        int rem = data.length - i;
        if (rem == 1) {
            int n = (data[i] & 0xFF) << 16;
            sb.append(B64[(n >>> 18) & 63]).append(B64[(n >>> 12) & 63]).append("==");
        } else if (rem == 2) {
            int n = ((data[i] & 0xFF) << 16) | ((data[i + 1] & 0xFF) << 8);
            sb.append(B64[(n >>> 18) & 63]).append(B64[(n >>> 12) & 63])
                    .append(B64[(n >>> 6) & 63]).append('=');
        }
        return sb.toString();
    }

    /** Result of parsing one client frame from a buffer. */
    public static final class ParsedFrame {
        public final int opcode;
        public final boolean fin;
        public final byte[] payload;
        /** Number of bytes consumed from the buffer. */
        public final int consumed;

        ParsedFrame(int opcode, boolean fin, byte[] payload, int consumed) {
            this.opcode = opcode;
            this.fin = fin;
            this.payload = payload;
            this.consumed = consumed;
        }
    }

    private AosWsFrame() {}

    /** Server response value for the handshake: base64(sha1(key + GUID)). */
    public static String acceptToken(String clientKey) {
        try {
            MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
            byte[] digest = sha1.digest((clientKey + GUID).getBytes(StandardCharsets.UTF_8));
            return base64Encode(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-1 must be available", e);
        }
    }

    /** Encode one unmasked server frame. */
    public static byte[] encodeServerFrame(int opcode, byte[] payload) {
        return encodeServerFrame(opcode, payload, 0, payload == null ? 0 : payload.length);
    }

    /** Encode one unmasked server frame from payload[off .. off+len). */
    public static byte[] encodeServerFrame(int opcode, byte[] payload, int off, int len) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(14 + Math.max(len, 0));
        out.write(0x80 | (opcode & 0x0F)); // FIN + opcode
        if (len < 126) {
            out.write(len);
        } else if (len <= 0xFFFF) {
            out.write(126);
            out.write((len >>> 8) & 0xFF);
            out.write(len & 0xFF);
        } else {
            out.write(127);
            for (int i = 7; i >= 0; i--) out.write((int) (((long) len >>> (8 * i)) & 0xFF));
        }
        if (payload != null && len > 0) out.write(payload, off, len);
        return out.toByteArray();
    }

    /**
     * Try to parse one client (masked) frame from {@code buf}.
     *
     * @return null if the buffer does not yet hold a complete frame
     * @throws IllegalArgumentException on protocol violation (unmasked client frame,
     *         bad opcode, 32-bit-length overflow)
     */
    public static ParsedFrame decodeClientFrame(byte[] buf, int off, int len) {
        if (len - off < 2) return null;
        int b0 = buf[off] & 0xFF;
        int b1 = buf[off + 1] & 0xFF;
        boolean fin = (b0 & 0x80) != 0;
        int opcode = b0 & 0x0F;
        boolean masked = (b1 & 0x80) != 0;
        long payloadLen = b1 & 0x7F;

        int pos = off + 2;
        if (payloadLen == 126) {
            if (len - pos < 2) return null;
            payloadLen = ((buf[pos] & 0xFF) << 8) | (buf[pos + 1] & 0xFF);
            pos += 2;
        } else if (payloadLen == 127) {
            if (len - pos < 8) return null;
            payloadLen = 0;
            for (int i = 0; i < 8; i++) {
                payloadLen = (payloadLen << 8) | (buf[pos + i] & 0xFF);
            }
            pos += 8;
        }
        if (payloadLen < 0 || payloadLen > (1L << 31)) {
            throw new IllegalArgumentException("frame length out of range: " + payloadLen);
        }
        if (!masked) {
            throw new IllegalArgumentException("client frame must be masked (RFC 6455 §5.1)");
        }
        if (len - pos < 4) return null;
        byte[] mask = new byte[]{buf[pos], buf[pos + 1], buf[pos + 2], buf[pos + 3]};
        pos += 4;
        if (len - pos < payloadLen) return null;

        byte[] payload = new byte[(int) payloadLen];
        for (int i = 0; i < payloadLen; i++) {
            payload[i] = (byte) (buf[pos + i] ^ mask[i & 3]);
        }
        return new ParsedFrame(opcode, fin, payload, (int) (pos + payloadLen - off));
    }

    /** Build a masked client frame (used by the Node/Java test clients and tests). */
    public static byte[] encodeClientFrame(int opcode, byte[] payload, byte[] mask) {
        int len = payload == null ? 0 : payload.length;
        ByteArrayOutputStream out = new ByteArrayOutputStream(14 + len);
        out.write(0x80 | (opcode & 0x0F));
        if (len < 126) {
            out.write(0x80 | len);
        } else if (len <= 0xFFFF) {
            out.write(0x80 | 126);
            out.write((len >>> 8) & 0xFF);
            out.write(len & 0xFF);
        } else {
            out.write(0x80 | 127);
            for (int i = 7; i >= 0; i--) out.write((int) (((long) len >>> (8 * i)) & 0xFF));
        }
        out.write(mask, 0, 4);
        for (int i = 0; i < len; i++) {
            out.write(payload[i] ^ mask[i & 3]);
        }
        return out.toByteArray();
    }
}