/*
 * Android-On-Screen — minimal WebSocket server for the M5A audio channel.
 *
 * Copyright (C) 2024-2025 Android-On-Screen contributors
 * SPDX-License-Identifier: GPL-2.0-only
 *
 * Accepts WebSocket connections on a dedicated port (VNC port + 1), performs
 * the RFC 6455 opening handshake, sends a JSON "hello" text frame describing
 * the audio format, then broadcasts binary PCM frames to all connected clients.
 *
 * LAN-only, same policy as the VNC/HTTP ports (M1 core): binds to the device's
 * WiFi IPv4 address (never a wildcard) and applies the LanGuard CIDR table
 * fail-closed to every accepted peer — a peer not on the LAN is closed
 * immediately and reported to the on-device event log.
 *
 * Deliberately minimal: no extensions (permessage-deflate etc.), no TLS (LAN-only,
 * plaintext is the documented tradeoff — see Plan.md Q6), one accept thread +
 * one reader thread per connection; broadcast synchronized on the client list.
 */
package com.androidonscreen.app.audio;

import android.util.Log;

import com.androidonscreen.app.LanGuard;
import com.androidonscreen.app.MainService;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public class AosAudioWebSocketServer {

    private static final String TAG = "AOS-Audio";
    private static final String TAG_LAN = "AOS-LanGuard";
    private static final int MAX_HANDSHAKE_BYTES = 16 * 1024;
    private static final int MAX_FRAME_BYTES = 1024 * 1024; // clients must not send us bulk data

    private ServerSocket mServerSocket;
    private Thread mAcceptThread;
    private volatile boolean mRunning;

    /**
     * LAN-only peer-filter table (same LanGuard CIDRs the native VNC filter uses).
     * null = fail-closed: deny every peer until the facade pushes a table.
     */
    private volatile List<String> mPeerCidrs;

    private final List<Socket> mClients = new ArrayList<>();

    /**
     * Audio format announced in the hello frame, sent to every client at connect time.
     * Mutable: the facade updates it when capture starts/stops AFTER the server is up,
     * so late-connecting clients see the current state (not the construction-time one).
     */
    private volatile String mHelloJson;

    public interface ClientGoneListener {
        void onClientGone();
    }

    /** Called after a client completes the handshake and is registered (facade mute policy). */
    public interface ClientJoinedListener {
        void onClientJoined();
    }

    /** Called with the text payload of any TEXT frame a client sends (M5B mute commands). */
    public interface ClientCommandListener {
        void onClientCommand(String text);
    }

    private ClientGoneListener mClientGoneListener;
    private ClientJoinedListener mClientJoinedListener;
    private ClientCommandListener mClientCommandListener;

    public AosAudioWebSocketServer(String helloJson) {
        mHelloJson = helloJson;
    }

    public void setClientGoneListener(ClientGoneListener l) {
        mClientGoneListener = l;
    }

    public void setClientJoinedListener(ClientJoinedListener l) {
        mClientJoinedListener = l;
    }

    public void setClientCommandListener(ClientCommandListener l) {
        mClientCommandListener = l;
    }

    /** Update the hello announced to future connections (capture state changed). */
    public void setHelloJson(String helloJson) {
        if (helloJson != null) {
            Log.i(TAG, "WS hello updated: " + helloJson);
            mHelloJson = helloJson;
        }
    }

    /**
     * Set the LAN-only peer-filter table (LanGuard CIDRs). Must be called before
     * {@link #start}; until then every peer is denied (fail-closed).
     */
    public void setPeerCidrs(List<String> cidrs) {
        mPeerCidrs = cidrs;
    }

    /**
     * Start listening on {@code bindAddress} (the device's WiFi IPv4 — never a
     * wildcard, LAN-only policy) at the given port. Returns true on success.
     */
    public boolean start(String bindAddress, int port) {
        if (mRunning) return true;
        if (bindAddress == null || bindAddress.isEmpty()) {
            Log.e(TAG_LAN, "WS server: refusing to bind without a WiFi IPv4 address (LAN-only policy)");
            return false;
        }
        try {
            mServerSocket = new ServerSocket();
            mServerSocket.setReuseAddress(true);
            mServerSocket.bind(new InetSocketAddress(bindAddress, port));
        } catch (IOException e) {
            Log.e(TAG, "WS server: bind to " + bindAddress + ":" + port + " failed: " + e);
            closeQuietly(mServerSocket);
            mServerSocket = null;
            return false;
        }
        mRunning = true;
        mAcceptThread = new Thread(this::acceptLoop, "AosAudioWsAccept");
        mAcceptThread.setDaemon(true);
        mAcceptThread.start();
        Log.i(TAG, "WS server: listening on " + bindAddress + ":" + port + ", hello=" + mHelloJson);
        return true;
    }

    public void stop() {
        if (!mRunning) return;
        mRunning = false;
        closeQuietly(mServerSocket);
        mServerSocket = null;
        synchronized (mClients) {
            for (Socket s : mClients) closeQuietly(s);
            mClients.clear();
        }
        if (mAcceptThread != null) {
            try {
                mAcceptThread.join(1000);
            } catch (InterruptedException ignored) {
            }
            mAcceptThread = null;
        }
        Log.i(TAG, "WS server: stopped");
    }

    public boolean isRunning() {
        return mRunning;
    }

    public int clientCount() {
        synchronized (mClients) {
            return mClients.size();
        }
    }

    private void acceptLoop() {
        Log.d(TAG, "WS accept loop running");
        while (mRunning) {
            Socket s;
            try {
                s = mServerSocket.accept();
            } catch (IOException e) {
                if (mRunning) Log.w(TAG, "WS accept failed: " + e);
                continue; // socket closed on stop() => mRunning false => loop exits
            }
            Thread t = new Thread(() -> handleConnection(s), "AosAudioWsConn");
            t.setDaemon(true);
            t.start();
        }
        Log.d(TAG, "WS accept loop exited");
    }

    private void handleConnection(Socket s) {
        String peer = safePeer(s);
        // M1 LAN-only policy, same as the native VNC peer filter: right after accept,
        // before any byte of the handshake is read. Fail-closed — a null table or an
        // off-LAN peer is denied and reported to the on-device event log.
        String peerIp = barePeerIp(s);
        if (!LanGuard.isAllowed(peerIp, mPeerCidrs)) {
            Log.w(TAG_LAN, "WS audio: rejecting peer " + peerIp + " — not on LAN (table="
                    + (mPeerCidrs == null ? "null, fail-closed" : mPeerCidrs.size() + " entries") + ")");
            MainService.onAosPeerBlocked("audio", peerIp, "not on LAN");
            closeQuietly(s);
            return;
        }
        FrameReader frameReader = new FrameReader(); // per-connection, thread-confined
        boolean registered = false;
        try {
            s.setSoTimeout(15_000);
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();

            // --- HTTP Upgrade handshake ---
            String requestLine = readHandshakeLine(in);
            if (requestLine == null) {
                closeQuietly(s);
                return;
            }
            String wsKey = null;
            boolean upgradeHeader = false;
            String headerLine;
            while ((headerLine = readHandshakeLine(in)) != null && !headerLine.isEmpty()) {
                if (headerLine.regionMatches(true, 0, "sec-websocket-key:", 0, 18)) {
                    wsKey = headerLine.substring(18).trim();
                } else if (headerLine.regionMatches(true, 0, "upgrade:", 0, 8)) {
                    // NOTE: the Upgrade token lives in a HEADER, not the request line
                    // (request line is just "GET / HTTP/1.1") — T10 caught this.
                    upgradeHeader = "websocket".equalsIgnoreCase(headerLine.substring(8).trim());
                }
                // All other headers intentionally ignored: LAN-only deployment, and the
                // VNC password already gates the main channel. Audio is one-way playback.
            }
            if (wsKey == null || !upgradeHeader) {
                Log.w(TAG, "WS handshake from " + peer + ": not a WebSocket upgrade request");
                writePlainHttpResponse(out, 400, "Bad Request");
                closeQuietly(s);
                return;
            }

            String accept = AosWsFrame.acceptToken(wsKey);
            String response = "HTTP/1.1 101 Switching Protocols\r\n"
                    + "Upgrade: websocket\r\n"
                    + "Connection: Upgrade\r\n"
                    + "Sec-WebSocket-Accept: " + accept + "\r\n"
                    + "\r\n";
            out.write(response.getBytes(StandardCharsets.US_ASCII));
            out.flush();

            // Browsers send nothing on an idle audio WS (no app-level pings), so a
            // read timeout here would drop healthy connections every 15 s — observed
            // flapping with the M5B mute policy. Idle is normal; dead clients are
            // reaped by failed writes in broadcastPcm/broadcastText instead.
            s.setSoTimeout(0);

            // hello frame describes the audio format. It MUST go out before the
            // client joins the broadcast group: onClientJoined() can trigger the
            // M5B mute-policy broadcast, and a client that receives a mute frame
            // before its hello desynchronises players (and our T10 test).
            sendFrame(out, AosWsFrame.OP_TEXT, mHelloJson.getBytes(StandardCharsets.UTF_8));

            synchronized (mClients) {
                mClients.add(s);
            }
            registered = true;
            Log.i(TAG, "WS client connected: " + peer + " (now " + clientCount() + ")");
            if (mClientJoinedListener != null) mClientJoinedListener.onClientJoined();

            // read loop: close/ping are protocol; TEXT frames carry small JSON
            // commands from the browser player (e.g. {"cmd":"mute","on":true})
            while (mRunning) {
                AosWsFrame.ParsedFrame f = frameReader.read(in);
                if (f == null) break; // EOF
                if (f.opcode == AosWsFrame.OP_CLOSE) {
                    sendFrame(out, AosWsFrame.OP_CLOSE, new byte[0]);
                    break;
                } else if (f.opcode == AosWsFrame.OP_PING) {
                    sendFrame(out, AosWsFrame.OP_PONG, f.payload);
                } else if (f.opcode == AosWsFrame.OP_TEXT) {
                    String text = new String(f.payload, StandardCharsets.UTF_8);
                    Log.i(TAG, "WS text command from " + peer + ": " + text);
                    if (mClientCommandListener != null) mClientCommandListener.onClientCommand(text);
                }
                // other opcodes (binary from client) intentionally ignored
            }
        } catch (IOException e) {
            Log.d(TAG, "WS connection " + peer + " ended: " + e);
        } catch (IllegalArgumentException e) {
            Log.w(TAG, "WS protocol violation from " + peer + ": " + e.getMessage());
        } finally {
            boolean removed;
            synchronized (mClients) {
                removed = registered && mClients.remove(s);
            }
            closeQuietly(s);
            Log.i(TAG, "WS client gone: " + peer + " (now " + clientCount() + ")" + (removed ? "" : " [not registered]"));
            if (removed && mClientGoneListener != null) mClientGoneListener.onClientGone();
        }
    }

    /** Broadcast raw PCM bytes as one binary frame to all connected clients. */
    public void broadcastPcm(byte[] pcm, int off, int len) {
        if (!mRunning || len <= 0) return;
        synchronized (mClients) {
            for (Socket s : mClients) {
                try {
                    OutputStream out = s.getOutputStream();
                    out.write(AosWsFrame.encodeServerFrame(AosWsFrame.OP_BINARY, pcm, off, len));
                } catch (IOException e) {
                    // dead client: drop it here; its reader thread will exit and log too
                    Log.d(TAG, "WS broadcast to " + safePeer(s) + " failed: " + e);
                    mClients.remove(s);
                    closeQuietly(s);
                }
            }
        }
    }

    /** Broadcast a JSON text frame (e.g. mid-stream format updates) to all clients. */
    public void broadcastText(String text) {
        if (!mRunning || text == null) return;
        byte[] payload = text.getBytes(StandardCharsets.UTF_8);
        byte[] frame = AosWsFrame.encodeServerFrame(AosWsFrame.OP_TEXT, payload);
        synchronized (mClients) {
            for (Socket s : mClients) {
                try {
                    OutputStream out = s.getOutputStream();
                    out.write(frame);
                    out.flush();
                } catch (IOException e) {
                    Log.d(TAG, "WS text broadcast to " + safePeer(s) + " failed: " + e);
                    mClients.remove(s);
                    closeQuietly(s);
                }
            }
        }
    }

    private void sendFrame(OutputStream out, int opcode, byte[] payload) throws IOException {
        out.write(AosWsFrame.encodeServerFrame(opcode, payload, 0, payload.length));
        out.flush();
    }

    /** Read one CRLF-terminated line (handshake). Returns null on EOF. */
    private static String readHandshakeLine(InputStream in) throws IOException {
        ByteArrayOutputStream sb = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1) {
            if (sb.size() > MAX_HANDSHAKE_BYTES) throw new IOException("handshake too large");
            if (c == '\n') break;
            if (c == '\r') continue;
            sb.write(c);
        }
        if (c == -1 && sb.size() == 0) return null; // clean EOF
        return new String(sb.toByteArray(), StandardCharsets.US_ASCII);
    }

    /** Incremental client-frame reader: buffers until one full frame is available. */
    private static final class FrameReader {
        private byte[] buf = new byte[8192];
        private int len;

        AosWsFrame.ParsedFrame read(InputStream in) throws IOException {
            while (true) {
                AosWsFrame.ParsedFrame f = AosWsFrame.decodeClientFrame(buf, 0, len);
                if (f != null) {
                    System.arraycopy(buf, f.consumed, buf, 0, len - f.consumed);
                    len -= f.consumed;
                    return f;
                }
                if (len >= MAX_FRAME_BYTES) throw new IllegalArgumentException("frame too large");
                if (len == buf.length) {
                    byte[] bigger = new byte[buf.length * 2];
                    System.arraycopy(buf, 0, bigger, 0, len);
                    buf = bigger;
                }
                int r = in.read(buf, len, buf.length - len);
                if (r < 0) return null; // EOF
                len += r;
            }
        }
    }

    private static String safePeer(Socket s) {
        try {
            return s.getRemoteSocketAddress().toString();
        } catch (Exception e) {
            return "?";
        }
    }

    /** Bare peer IP without port/scope decorations, for the LanGuard table check. */
    private static String barePeerIp(Socket s) {
        try {
            return s.getInetAddress() != null ? s.getInetAddress().getHostAddress() : null;
        } catch (Exception e) {
            return null; // fail-closed downstream
        }
    }

    private static void writePlainHttpResponse(OutputStream out, int code, String reason) {
        try {
            out.write(("HTTP/1.1 " + code + " " + reason + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            out.flush();
        } catch (IOException ignored) {
        }
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c != null) try {
            c.close();
        } catch (IOException ignored) {
        }
    }
}