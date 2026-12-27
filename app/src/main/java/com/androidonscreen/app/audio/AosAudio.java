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
 * LAN-only: the WS server binds to the device's WiFi IPv4 address (never a
 * wildcard) and enforces the same LanGuard CIDR table fail-closed as the
 * VNC/HTTP ports (M1 policy). MainService hands us the bind address + table
 * and calls {@link #onInterfaceRebind} when the WiFi address changes.
 */
package com.androidonscreen.app.audio;

import android.content.Context;
import android.media.projection.MediaProjection;
import android.os.Build;
import android.util.Log;

import org.json.JSONObject;

import java.util.List;

import androidx.preference.PreferenceManager;

import com.androidonscreen.app.Constants;
import com.androidonscreen.app.capture.mediaprojection.MediaProjectionService;

public class AosAudio {

    private static final String TAG = "AOS-Audio";
    private static final String TAG_LAN = "AOS-LanGuard";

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
    /** WiFi IPv4 the WS server binds to (LAN-only; never a wildcard). */
    private String mBindAddress;
    /** LanGuard CIDR table the WS server enforces (null = fail-closed deny-all). */
    private List<String> mPeerCidrs;
    /** VNC password the audio WS auth challenge is verified against. */
    private String mPassword;

    /* ---- M5B: silence-the-phone-while-streaming policy ---- */
    private Context mAppContext;
    /** null = follow automatic policy; TRUE/FALSE = browser-button override for this session. */
    private Boolean mManualMute;
    /** Whether we currently hold the phone's media volume at 0. */
    private boolean mPhoneMuted;

    /**
     * Start audio streaming if enabled in settings. Called from the MainService
     * vncStartServer chokepoint after the VNC server started successfully.
     *
     * @param vncPort     the RFB port in use; the WS port is vncPort + 1
     * @param bindAddress the device's WiFi IPv4 address — the WS server binds to
     *                    it (never a wildcard); null/empty means refuse to start
     * @param lanCidrs    the LanGuard peer-filter table (null = fail-closed deny-all)
     * @param password    the VNC password; the audio WS auth challenge is verified
     *                    against it (SHA-256 nonce challenge, see AosWsAuth)
     */
    public synchronized void startIfEnabled(Context context, int vncPort, String bindAddress,
                                            List<String> lanCidrs, String password) {
        if (mWsServer != null && mWsServer.isRunning()) {
            Log.i(TAG, "startIfEnabled: already running on port " + mWsPort + ", ignoring");
            return;
        }
        if (vncPort < 1) {
            Log.e(TAG, "startIfEnabled: refusing — vncPort " + vncPort + " is not a valid port");
            return;
        }
        boolean enabled = PreferenceManager.getDefaultSharedPreferences(context)
                .getBoolean(Constants.PREFS_KEY_SETTINGS_AUDIO, true);
        if (!enabled) {
            Log.i(TAG, "startIfEnabled: audio streaming disabled in settings, skipping");
            return;
        }
        if (bindAddress == null || bindAddress.isEmpty()) {
            Log.e(TAG, "startIfEnabled: refusing — no WiFi IPv4 address to bind to (LAN-only policy)");
            return;
        }

        mAppContext = context.getApplicationContext();
        mManualMute = null;
        mPhoneMuted = false;
        mVncPort = vncPort;
        mWsPort = vncPort + 1;
        mBindAddress = bindAddress;
        mPeerCidrs = lanCidrs;
        mPassword = password;
        Log.i(TAG, "startIfEnabled: vncPort=" + vncPort + " -> wsPort=" + mWsPort
                + " bind=" + bindAddress + " sdk=" + Build.VERSION.SDK_INT);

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

        AosAudioWebSocketServer server = newWsServer(hello);
        server.setPeerCidrs(lanCidrs);
        if (!server.start(bindAddress, mWsPort)) {
            Log.e(TAG, "startIfEnabled: WS bind on " + bindAddress + ":" + mWsPort + " failed, audio disabled");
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
     * Build a WS server with the facade's listeners attached. Shared by
     * {@link #startIfEnabled} and {@link #onInterfaceRebind} so both paths
     * wire the mute-policy/command callbacks identically.
     */
    private AosAudioWebSocketServer newWsServer(String hello) {
        AosAudioWebSocketServer server = new AosAudioWebSocketServer(hello);
        server.setPassword(mPassword);
        // M5B: mute policy follows client connections; browser may also command it per session
        server.setClientJoinedListener(this::onClientJoined);
        server.setClientGoneListener(this::onClientGone);
        server.setClientCommandListener(this::onClientCommand);
        return server;
    }

    /**
     * The WiFi interface's IPv4 address changed underneath us (MainService rebind
     * succeeded): tear the WS server down and re-create it on the new address +
     * table, keeping the running capture. Connected browsers drop and must reload;
     * the mute policy re-evaluates with the (now zero) client count.
     */
    public synchronized void onInterfaceRebind(String bindAddress, List<String> lanCidrs) {
        if (mWsServer == null || !mWsServer.isRunning()) {
            Log.i(TAG, "onInterfaceRebind: WS server not running, nothing to rebind");
            return;
        }
        int port = mWsPort;
        String hello = (mCapturer != null) ? mCapturer.infoJson("hello") : UNSUPPORTED_HELLO;
        Log.i(TAG, "onInterfaceRebind: " + mBindAddress + ":" + port + " -> "
                + bindAddress + ":" + port + " (capture kept: " + (mCapturer != null) + ")");
        mWsServer.stop();
        mWsServer = null;
        mBindAddress = bindAddress;
        mPeerCidrs = lanCidrs;
        if (bindAddress == null || bindAddress.isEmpty()) {
            Log.e(TAG_LAN, "onInterfaceRebind: no WiFi IPv4 to rebind to; audio channel down until next rebind");
            return;
        }
        AosAudioWebSocketServer server = newWsServer(hello);
        server.setPeerCidrs(lanCidrs);
        if (!server.start(bindAddress, port)) {
            Log.e(TAG_LAN, "onInterfaceRebind: rebind to " + bindAddress + ":" + port
                    + " failed; audio channel down until next rebind");
            return;
        }
        mWsServer = server;
        updateMutePolicy(); // old clients were dropped; re-evaluate with the new state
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
            updateMutePolicy(); // capture now active: may silence the phone for connected browsers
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
        updateMutePolicy(); // no capture => no point silencing the phone
    }

    /* ---- M5B: silence-the-phone policy ---- */

    /** Throttle for capture retries triggered by client connections. */
    private long mLastCaptureRetryMs;
    private static final long CAPTURE_RETRY_INTERVAL_MS = 10_000;

    private void onClientJoined() {
        retryCaptureIfPossible();
        if (!AosAudioCapturer.isSupported()) {
            // Below API 29: audio capture is unavailable; leave the phone's audio
            // completely untouched and do not emit mute-state broadcasts.
            return;
        }
        updateMutePolicy();
        // always tell every player the current phone-mute state so buttons sync
        broadcastMuteState();
    }

    /**
     * If capture is inactive but a MediaProjection exists, try to start it again.
     * Recovers from transient failures (e.g. capturer start raced the projection
     * setup) without requiring a full service restart. Throttled to one attempt
     * per CAPTURE_RETRY_INTERVAL_MS.
     */
    private synchronized void retryCaptureIfPossible() {
        if (mCapturer != null || mWsServer == null) return;
        long now = System.currentTimeMillis();
        if (now - mLastCaptureRetryMs < CAPTURE_RETRY_INTERVAL_MS) return;
        mLastCaptureRetryMs = now;
        MediaProjection mp = MediaProjectionService.getMediaProjection();
        if (mp == null) {
            Log.i(TAG, "retryCapture: client joined but no MediaProjection yet");
            return;
        }
        Log.i(TAG, "retryCapture: client joined, retrying capturer start");
        if (startCapturer(mp)) {
            mWsServer.setHelloJson(mCapturer.infoJson("hello"));
            mWsServer.broadcastText(mCapturer.infoJson("update"));
            Log.i(TAG, "retryCapture: capture started, clients notified");
            updateMutePolicy();
        } else {
            Log.w(TAG, "retryCapture: capturer start failed again");
        }
    }

    private void onClientGone() {
        updateMutePolicy();
    }

    /** Browser command: {"cmd":"mute","on":true|false} — per-session override. */
    private void onClientCommand(String text) {
        if (!AosAudioCapturer.isSupported() || mCapturer == null) {
            Log.d(TAG, "onClientCommand: ignoring command while audio capture is unavailable: " + text);
            return;
        }
        try {
            JSONObject o = new JSONObject(text);
            if ("mute".equals(o.optString("cmd")) && o.has("on")) {
                boolean on = o.optBoolean("on");
                Log.i(TAG, "onClientCommand: manual mute -> " + on + " (previous: " + mManualMute + ")");
                mManualMute = on;
                updateMutePolicy();
                return;
            }
            Log.d(TAG, "onClientCommand: ignoring unrecognized command: " + text);
        } catch (Exception e) {
            Log.w(TAG, "onClientCommand: bad JSON from client: " + text + " (" + e + ")");
        }
    }

    /** Settings UI (MainActivity) changed the mute preference; same process, re-evaluate now. */
    public synchronized void onMuteSettingChanged() {
        Log.i(TAG, "onMuteSettingChanged: re-evaluating phone-mute policy (running="
                + (mWsServer != null && mWsServer.isRunning()) + ")");
        updateMutePolicy();
    }

    /**
     * Desired phone-silence state, as a pure decision function (package-private
     * static so JVM tests can exercise the transitions without Android):
     *
     * - no clients connected => never muted (and the stale manual override is
     *   cleared by the caller — a "client" choice must not survive into the next
     *   session and strand the phone silent)
     * - no active capture => never muted (nothing is playing anyway)
     * - manual override (browser mute command) => the override, while a session
     *   with capture is live
     * - otherwise => the user's "silence the phone" preference
     */
    static boolean computeDesiredMute(Boolean manualMute, boolean pref, boolean capturing, int clientCount) {
        if (clientCount == 0 || !capturing) return false;
        if (manualMute != null) return manualMute;
        return pref;
    }

    /**
     * Applies the policy above and broadcasts the new state to all players.
     */
    private synchronized void updateMutePolicy() {
        if (mWsServer == null || !mWsServer.isRunning() || mAppContext == null) return;
        // The last client leaving invalidates any manual override: clear it so a
        // browser that chose "client" (phone silent) and then vanished cannot
        // strand the phone muted for the next session or for local playback.
        if (mWsServer.clientCount() == 0 && mManualMute != null) {
            Log.i(TAG, "updateMutePolicy: no clients left — clearing stale manual mute override");
            mManualMute = null;
        }
        boolean pref = androidx.preference.PreferenceManager.getDefaultSharedPreferences(mAppContext)
                .getBoolean(Constants.PREFS_KEY_SETTINGS_MUTE_LOCAL, true);
        boolean desired = computeDesiredMute(mManualMute, pref, mCapturer != null, mWsServer.clientCount());
        if (desired == mPhoneMuted) return;
        Log.i(TAG, "updateMutePolicy: " + (desired ? "SILENCING phone (media volume -> 0)"
                : "un-silencing phone (restoring volume)")
                + " [manual=" + mManualMute + " capturing=" + (mCapturer != null)
                + " clients=" + mWsServer.clientCount() + "]");
        if (desired) {
            AosPhoneMute.start(mAppContext);
        } else {
            AosPhoneMute.stop(mAppContext);
        }
        mPhoneMuted = desired;
        broadcastMuteState();
    }

    private void broadcastMuteState() {
        if (mWsServer != null && mWsServer.isRunning()) {
            mWsServer.broadcastText("{\"type\":\"mute\",\"on\":" + mPhoneMuted + "}");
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
        // M5B: never leave the phone silent after the session is over
        if (mPhoneMuted && mAppContext != null) {
            Log.i(TAG, "stop: restoring phone media volume");
            AosPhoneMute.stop(mAppContext);
        }
        mPhoneMuted = false;
        mManualMute = null;
        mWsPort = -1;
        mVncPort = -1;
        mBindAddress = null;
        mPeerCidrs = null;
        mPassword = null;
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