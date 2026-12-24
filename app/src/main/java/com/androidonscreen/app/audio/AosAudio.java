/*
 * Android-On-Screen — audio streaming facade (M5A).
 *
 * Copyright (C) 2024-2025 Android-On-Screen contributors
 * SPDX-License-Identifier: GPL-2.0-only
 *
 * Ties together the three audio pieces:
 *  - AosAudioCapturer       (MediaProjection AudioPlaybackCapture, API 29+)
 *  - AosAudioWebSocketServer (RFC 6455 server on VNC port + 1)
 *  - the noVNC web player    (assets/novnc/app/aos-audio.js)
 *
 * Lifecycle: MainService starts us after the VNC server is up; MediaProjection
 * may arrive later (async permission flow), in which case the WS server first
 * announces {"supported":false} and an "update" frame is broadcast once real
 * capture starts. MainService stops us in onDestroy().
 *
 * LAN-only: the WS port is covered by the same M1 peer-filter policy as the
 * VNC/HTTP ports (same-subnet RFC 1918 bind via the WiFi interface).
 */
package com.androidonscreen.app.audio;

import android.content.Context;
import android.media.projection.MediaProjection;
import android.os.Build;
import android.util.Log;

import androidx.preference.PreferenceManager;

import com.androidonscreen.app.Constants;
import com.androidonscreen.app.capture.mediaprojection.MediaProjectionService;

public class AosAudio {

    private static final String TAG = "AOS-Audio";

    /** Announced when capture is unavailable (API < 29, no projection, capture failed). */
    public static final String UNSUPPORTED_HELLO =
            "{\"type\":\"hello\",\"supported\":false,\"codec\":\"none\"}";
    public static final String UNSUPPORTED_UPDATE =
            "{\"type\":\"update\",\"supported\":false,\"codec\":\"none\"}";

    private static volatile AosAudio sInstance;

    public static AosAudio getInstance() {
        if (sInstance == null) {
            synchronized (AosAudio.class) {
                if (sInstance == null) sInstance = new AosAudio();
            }
        }
        return sInstance;
    }

    private AosAudioWebSocketServer mWsServer;
    private AosAudioCapturer mCapturer;
    private int mWsPort = -1;
    private int mVncPort = -1;

    /**
     * Start audio streaming if enabled in settings. Called from the MainService
     * vncStartServer chokepoint after the VNC server started successfully.
     *
     * @param vncPort the RFB port in use; the WS port is vncPort + 1
     */
    public synchronized void startIfEnabled(Context context, int vncPort) {
        if (mWsServer != null && mWsServer.isRunning()) {
            Log.i(TAG, "startIfEnabled: already running on port " + mWsPort + ", ignoring");
            return;
        }
        boolean enabled = PreferenceManager.getDefaultSharedPreferences(context)
                .getBoolean(Constants.PREFS_KEY_SETTINGS_AUDIO, true);
        if (!enabled) {
            Log.i(TAG, "startIfEnabled: audio streaming disabled in settings, skipping");
            return;
        }

        mVncPort = vncPort;
        mWsPort = vncPort + 1;
        Log.i(TAG, "startIfEnabled: vncPort=" + vncPort + " -> wsPort=" + mWsPort
                + " sdk=" + Build.VERSION.SDK_INT);

        // Try to start capture immediately if a MediaProjection is already up
        // (e.g. service restart while projection persists); otherwise the hello
        // says unsupported until MediaProjectionService calls onProjectionReady().
        String hello = UNSUPPORTED_HELLO;
        MediaProjection mp = MediaProjectionService.getMediaProjection();
        if (mp != null) {
            if (startCapturer(mp)) {
                hello = mCapturer.infoJson("hello");
            }
        } else {
            Log.i(TAG, "startIfEnabled: no MediaProjection yet; WS will announce unsupported "
                    + "until projection arrives via onProjectionReady()");
        }

        AosAudioWebSocketServer server = new AosAudioWebSocketServer(hello);
        if (!server.start(mWsPort)) {
            Log.e(TAG, "startIfEnabled: WS bind on port " + mWsPort + " failed, audio disabled");
            stopCapturer();
            mWsPort = -1;
            mVncPort = -1;
            return;
        }
        mWsServer = server;
        Log.i(TAG, "startIfEnabled: audio channel up on ws port " + mWsPort
                + " (capture " + (mCapturer != null ? "active" : "inactive") + ")");
    }

    /**
     * Hook: MediaProjectionService reports the projection is up (postResult(true)).
     * If our WS server is running but capture is not, start capture now and tell
     * connected clients via an "update" frame.
     */
    public synchronized void onProjectionReady(MediaProjection mp) {
        Log.i(TAG, "onProjectionReady: projection=" + mp
                + " wsRunning=" + (mWsServer != null && mWsServer.isRunning())
                + " capturing=" + (mCapturer != null));
        if (mp == null) return;
        if (mWsServer == null || !mWsServer.isRunning()) {
            Log.i(TAG, "onProjectionReady: WS server not running, nothing to do "
                    + "(audio start happens with the VNC server)");
            return;
        }
        if (mCapturer != null) {
            Log.i(TAG, "onProjectionReady: already capturing, ignoring");
            return;
        }
        if (startCapturer(mp)) {
            // update the hello for LATE connectors, and push an update to CURRENT clients
            mWsServer.setHelloJson(mCapturer.infoJson("hello"));
            mWsServer.broadcastText(mCapturer.infoJson("update"));
            Log.i(TAG, "onProjectionReady: capture started, clients notified");
        } else {
            Log.w(TAG, "onProjectionReady: capturer start failed, staying unsupported");
        }
    }

    /** Hook: projection went away (user revoked / system stop). Capture stops, WS stays up. */
    public synchronized void onProjectionStopped() {
        Log.i(TAG, "onProjectionStopped: capturing=" + (mCapturer != null));
        if (stopCapturer() && mWsServer != null && mWsServer.isRunning()) {
            mWsServer.setHelloJson(UNSUPPORTED_HELLO);
            mWsServer.broadcastText(UNSUPPORTED_UPDATE);
        }
    }

    /** Full stop: capturer + WS server. Called from MainService.onDestroy(). */
    public synchronized void stop() {
        Log.i(TAG, "stop: tearing down audio channel (wsPort=" + mWsPort + ")");
        stopCapturer();
        if (mWsServer != null) {
            mWsServer.stop();
            mWsServer = null;
        }
        mWsPort = -1;
        mVncPort = -1;
    }

    private boolean startCapturer(MediaProjection mp) {
        if (!AosAudioCapturer.isSupported()) {
            Log.w(TAG, "startCapturer: AudioPlaybackCapture requires API 29+ (this device: "
                    + Build.VERSION.SDK_INT + "), no audio for this client");
            return false;
        }
        AosAudioCapturer capturer = new AosAudioCapturer(mp);
        boolean ok = capturer.start((pcm, len) -> {
            AosAudioWebSocketServer s = mWsServer;
            if (s != null && s.isRunning()) {
                s.broadcastPcm(pcm, 0, len);
            }
        });
        if (ok) {
            mCapturer = capturer;
        } else {
            capturer.stop();
        }
        return ok;
    }

    private boolean stopCapturer() {
        if (mCapturer == null) return false;
        mCapturer.stop();
        mCapturer = null;
        return true;
    }
}