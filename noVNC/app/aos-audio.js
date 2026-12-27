/*
 * Android-On-Screen — noVNC audio player (M5A).
 *
 * Copyright (C) 2024-2025 Android-On-Screen contributors
 * SPDX-License-Identifier: GPL-2.0-only
 *
 * Connects to the Android device's audio WebSocket (VNC port + 1), receives
 * a JSON "hello"/"update" frame describing the format, then continuous
 * binary frames of 16-bit stereo PCM @ 48 kHz (~20 ms chunks), and plays
 * them through the Web Audio API with a small jitter buffer.
 *
 * Session gating (M4): the WebSocket is only opened once ui.js fires
 * "aos:vnc-connected" (carrying the VNC password) and is torn down on
 * "aos:vnc-disconnected" — no audio traffic without a live VNC session.
 * The server then issues a nonce challenge which we answer with
 * SHA-256(nonce + ":" + password) (pure-JS SHA-256 below; crypto.subtle is
 * unavailable on plain-http origins), before any hello/PCM/command flows.
 *
 * Output selector (bottom-right, 4 segments): where the audio goes —
 *   mute   : nowhere        (phone silenced, browser silent)
 *   phone  : device only    (phone live, browser silent)
 *   both   : device + browser
 *   client : browser only   (phone silenced, browser plays)
 * The phone half drives the device's session mute override ({cmd:"mute"});
 * the browser half gates the master gain node. The choice persists per host
 * in localStorage; until the device reports its authoritative mute state the
 * selector shows nothing chosen, then lights up the segment that matches.
 *
 * Plain (non-module) script, injected by vnc.html. All diagnostics go to the
 * console under the "AOS-Audio" tag, mirroring the Android side's log tags.
 */
(function () {
    "use strict";
    var TAG = "AOS-Audio";
    function log() {
        var args = [TAG + ":"].concat([].slice.call(arguments));
        console.log.apply(console, args);
    }
    function warn() {
        var args = [TAG + " WARN:"].concat([].slice.call(arguments));
        console.warn.apply(console, args);
    }

    /* ---- endpoint discovery ---- */
    var params = new URLSearchParams(window.location.search);
    var host = params.get("host") || window.location.hostname;
    var vncPort = parseInt(params.get("port"), 10);
    if (!vncPort) {
        // droidVNC-NG convention: the built-in HTTP server listens on RFB port - 100
        // (RFB 5900 -> HTTP 5800), so invert to recover the VNC port. On default
        // ports location.port is "" — fall back to the protocol default, not NaN.
        var httpPort = parseInt(window.location.port, 10);
        if (!httpPort) httpPort = (window.location.protocol === "https:" ? 443 : 80);
        vncPort = httpPort + 100;
    }
    var wsPort = vncPort + 1;
    // IPv6 literals must be bracketed in a URL (fe80::1 -> [fe80::1])
    var wsHost = host.indexOf(":") >= 0 && host.charAt(0) !== "[" ? "[" + host + "]" : host;
    var wsUrl = "ws://" + wsHost + ":" + wsPort + "/";
    log("page host=" + host + " vncPort=" + vncPort + " -> audio ws " + wsUrl);

    /* ---- SHA-256 (pure JS, no deps) ------------------------------------------
     * crypto.subtle is undefined on plain-http:// origins (secure-context only),
     * and this page is served over http on the LAN — so implement SHA-256 here.
     * Input: UTF-8 string; output: lowercase hex digest. Standard FIPS 180-4.
     */
    var SHA_K = new Uint32Array([
        0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1,
        0x923f82a4, 0xab1c5ed5, 0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3,
        0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174, 0xe49b69c1, 0xefbe4786,
        0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
        0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147,
        0x06ca6351, 0x14292967, 0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13,
        0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85, 0xa2bfe8a1, 0xa81a664b,
        0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
        0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a,
        0x5b9cca4f, 0x682e6ff3, 0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208,
        0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2
    ]);

    function sha256Hex(text) {
        var bytes = new TextEncoder().encode(text); // UTF-8
        var len = bytes.length;
        var padded = ((((len + 8) >> 6) + 1) << 6); // len + 1 + pad + 8, mult of 64
        var buf = new Uint8Array(padded);
        buf.set(bytes);
        buf[len] = 0x80;
        var dv = new DataView(buf.buffer);
        var bitLenHi = Math.floor(len / 0x20000000); // len*8 high word (len < 2^32)
        var bitLenLo = (len << 3) >>> 0;             // len*8 low word
        dv.setUint32(padded - 8, bitLenHi);
        dv.setUint32(padded - 4, bitLenLo);
        var H = new Uint32Array([
            0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a,
            0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19
        ]);
        var w = new Uint32Array(64);
        var i, off;
        for (off = 0; off < padded; off += 64) {
            for (i = 0; i < 16; i++) w[i] = dv.getUint32(off + i * 4);
            for (i = 16; i < 64; i++) {
                var x = w[i - 15], y = w[i - 2];
                var s0 = ((x >>> 7) | (x << 25)) ^ ((x >>> 18) | (x << 14)) ^ (x >>> 3);
                var s1 = ((y >>> 17) | (y << 15)) ^ ((y >>> 19) | (y << 13)) ^ (y >>> 10);
                w[i] = (w[i - 16] + s0 + w[i - 7] + s1) >>> 0;
            }
            var a = H[0], b = H[1], c = H[2], d = H[3];
            var e = H[4], f = H[5], g = H[6], h = H[7];
            for (i = 0; i < 64; i++) {
                var S1 = ((e >>> 6) | (e << 26)) ^ ((e >>> 11) | (e << 21)) ^ ((e >>> 25) | (e << 7));
                var ch = (e & f) ^ (~e & g);
                var t1 = (h + S1 + ch + SHA_K[i] + w[i]) >>> 0;
                var S0 = ((a >>> 2) | (a << 30)) ^ ((a >>> 13) | (a << 19)) ^ ((a >>> 22) | (a << 10));
                var maj = (a & b) ^ (a & c) ^ (b & c);
                var t2 = (S0 + maj) >>> 0;
                h = g; g = f; f = e;
                e = (d + t1) >>> 0;
                d = c; c = b; b = a;
                a = (t1 + t2) >>> 0;
            }
            H[0] = (H[0] + a) >>> 0; H[1] = (H[1] + b) >>> 0;
            H[2] = (H[2] + c) >>> 0; H[3] = (H[3] + d) >>> 0;
            H[4] = (H[4] + e) >>> 0; H[5] = (H[5] + f) >>> 0;
            H[6] = (H[6] + g) >>> 0; H[7] = (H[7] + h) >>> 0;
        }
        var out = "";
        for (i = 0; i < 8; i++) out += ("00000000" + H[i].toString(16)).slice(-8);
        return out;
    }

    /* ---- status badge (hidden until device confirms supported audio) ---- */
    var badge = document.createElement("div");
    badge.id = "aos-audio-badge";
    badge.style.cssText = "position:fixed;bottom:8px;right:8px;z-index:9999;" +
        "background:rgba(0,0,0,.65);color:#eee;font:12px monospace;" +
        "padding:4px 8px;border-radius:4px;pointer-events:none;display:none;";
    function setBadge(text, color) {
        badge.textContent = "audio: " + text;
        badge.style.color = color || "#eee";
    }
    function ensureBadge() {
        if (!document.body) { setTimeout(ensureBadge, 200); return; }
        if (!badge.parentNode) document.body.appendChild(badge);
    }
    ensureBadge();

    /* ---- audio output selector (M5B+; hidden until audio is supported) ---- */
    var MODES = ["mute", "phone", "both", "client"];
    var MODE_HINTS = {
        mute: "silence both the phone and the browser",
        phone: "play on the phone only",
        both: "play on the phone and the browser",
        client: "silence the phone, play in the browser"
    };
    var STORE_KEY = "aos-audio-mode-" + host;
    var savedMode = null;
    try {
        var rawSaved = localStorage.getItem(STORE_KEY);
        if (rawSaved && MODES.indexOf(rawSaved) >= 0) savedMode = rawSaved;
    } catch (e) { /* private mode */ }
    var mode = null;           // null = not chosen yet (inferred from device state)
    var clientAudible = true;  // browser playback gate (master gain)
    var pendingMuteCmd = null; // device-mute command to flush once supported
    var phoneMuted = null;     // null = unknown until the device tells us
    var audioSupported = false;    // true only while device reports supported:true
    var everSupported = false;     // true once supported:true was seen in this VNC session
    var audioUnavailable = false;  // true when device reports supported:false (API < 29 etc.)
    var segBtns = {};

    var ctrl = document.createElement("div");
    ctrl.id = "aos-audio-ctrl";
    ctrl.style.cssText = "position:fixed;bottom:40px;right:8px;z-index:9999;" +
        "background:rgba(0,0,0,.65);border:1px solid #444;border-radius:6px;" +
        "padding:4px 6px;font:12px monospace;color:#bbb;user-select:none;display:none;";
    function setAudioUiVisible(visible) {
        var disp = visible ? "" : "none";
        badge.style.display = disp;
        ctrl.style.display = disp;
    }
    var capRow = document.createElement("div");
    capRow.style.cssText = "display:flex;justify-content:space-between;gap:12px;padding:0 2px 3px;";
    var capLeft = document.createElement("span");
    capLeft.textContent = "audio out";
    var capPhone = document.createElement("span");
    capRow.appendChild(capLeft);
    capRow.appendChild(capPhone);
    ctrl.appendChild(capRow);
    var segRow = document.createElement("div");
    segRow.style.cssText = "display:flex;gap:4px;";
    MODES.forEach(function (m) {
        var b = document.createElement("button");
        b.textContent = m;
        b.title = MODE_HINTS[m];
        b.style.cssText = "flex:1;background:rgba(255,255,255,.08);color:#bbb;" +
            "border:1px solid #555;border-radius:4px;padding:3px 8px;" +
            "font:12px monospace;cursor:pointer;";
        b.addEventListener("click", function () { applyMode(m, true, true); });
        segBtns[m] = b;
        segRow.appendChild(b);
    });
    ctrl.appendChild(segRow);

    function renderCtrl() {
        MODES.forEach(function (m) {
            var on = (m === mode);
            segBtns[m].style.background = on ? "#3f83f8" : "rgba(255,255,255,.08)";
            segBtns[m].style.color = on ? "#fff" : "#bbb";
            segBtns[m].style.borderColor = on ? "#3f83f8" : "#555";
        });
        if (phoneMuted === null) { capPhone.textContent = "phone: …"; capPhone.style.color = "#fc4"; }
        else if (phoneMuted) { capPhone.textContent = "phone: 🔇"; capPhone.style.color = "#f96"; }
        else { capPhone.textContent = "phone: 🔊"; capPhone.style.color = "#8f8"; }
    }
    function ensureCtrl() {
        if (!document.body) { setTimeout(ensureCtrl, 200); return; }
        if (!ctrl.parentNode) document.body.appendChild(ctrl);
    }
    function applyGain() {
        if (gainNode) gainNode.gain.value = clientAudible ? 1 : 0;
    }
    function sendMuteCmd(on) {
        if (!audioSupported) return; // never touch device audio when unsupported
        if (ws && ws.readyState === 1 && authenticated) {
            log("sending mute cmd", { cmd: "mute", on: on });
            ws.send(JSON.stringify({ cmd: "mute", on: on }));
        } else {
            pendingMuteCmd = on;
        }
    }
    /*
     * Apply an output mode.
     *   sendCmd — queue/send the device-mute half now (only when audio is supported)
     *   persist — remember the choice in localStorage
     * User clicks: (m, true, true). Restoring a saved choice: (m, true, false)
     * — the command still needs sending, storage is untouched. Inference from
     * the device's broadcast: (m, false, false) — nothing to command or save.
     */
    function applyMode(m, sendCmd, persist) {
        if (MODES.indexOf(m) < 0) return;
        mode = m;
        clientAudible = (m === "both" || m === "client");
        if (persist) {
            savedMode = m;
            try { localStorage.setItem(STORE_KEY, m); } catch (e) { /* private mode */ }
        }
        if (!clientAudible) chunks = []; // drop queued audio immediately
        applyGain();
        renderCtrl();
        var devMute = (m === "mute" || m === "client");
        if (sendCmd && audioSupported) sendMuteCmd(devMute);
        log("mode ->", m, "(phone " + (devMute ? "muted" : "live") +
            ", browser " + (clientAudible ? "on" : "off") + ")");
    }
    ensureCtrl();
    renderCtrl();
    setAudioUiVisible(false);

    /* ---- audio pipeline state ---- */
    var ctx = null;            // AudioContext
    var gainNode = null;       // master gain: output-selector browser-side gate
    var format = null;         // {sampleRate, channels, bits}
    var ws = null;
    var vncPassword = null;    // VNC password from aos:vnc-connected (M4 auth)
    var authenticated = false; // audio WS passed the nonce challenge
    var chunks = [];           // pending AudioBuffers (jitter buffer)
    var nextStart = 0;         // AudioContext time for the next chunk
    var totalMs = 0;
    var lastLogMs = 0;
    var gesturePending = false;

    var LEAD_S = 0.15;         // jitter buffer lead time
    var MAX_QUEUE = 40;        // ~800 ms at 20 ms chunks; drop older beyond this

    function int16ToFloat32(ab) {
        // ab is an ArrayBuffer (ws.binaryType='arraybuffer') — construct the view
        // directly from it; buf.buffer/buf.length do NOT exist on an ArrayBuffer
        // (that bug produced a 0-length view -> createBuffer(0 frames) NotSupportedError).
        var view = new Int16Array(ab);
        var out = new Float32Array(view.length);
        for (var i = 0; i < view.length; i++) out[i] = view[i] / 32768;
        return out;
    }

    function onFormat(info) {
        log("format frame:", JSON.stringify(info));
        if (!info.supported) {
            audioSupported = false;
            format = null;
            chunks = [];
            pendingMuteCmd = null;
            setAudioUiVisible(false);
            if (info.type === "hello") {
                // Device does not support web audio (e.g. Android 7-9): hide all
                // audio controls, leave the phone's audio untouched, and close
                // the side channel cleanly without retrying.
                log("device reports audio unsupported — hiding audio UI and detaching");
                audioUnavailable = true;
                detachSocket();
            }
            return;
        }
        audioSupported = true;
        everSupported = true;
        setAudioUiVisible(true);
        if (mode === null && savedMode) {
            log("restoring saved output mode:", savedMode);
            applyMode(savedMode, true, false);
        }
        flushPendingMuteCmd();
        format = {
            sampleRate: info.sampleRate || 48000,
            channels: info.channels || 2,
            bits: info.bits || 16
        };
        log("format accepted:", JSON.stringify(format));
        if (!ctx) {
            try {
                ctx = new (window.AudioContext || window.webkitAudioContext)({ sampleRate: format.sampleRate });
            } catch (e) {
                warn("AudioContext creation failed:", e);
                setBadge("error: no Web Audio", "#f88");
                return;
            }
            gainNode = ctx.createGain();
            gainNode.gain.value = clientAudible ? 1 : 0;
            gainNode.connect(ctx.destination);
            ctx.onstatechange = function () { log("AudioContext state:", ctx.state); };
            // autoplay policy: resume on first user gesture
            var resume = function () {
                if (ctx && ctx.state !== "running") {
                    ctx.resume().then(function () {
                        log("AudioContext resumed by user gesture");
                        if (format) setBadge("on", "#8f8");
                    });
                }
                document.removeEventListener("click", resume);
                document.removeEventListener("keydown", resume);
                document.removeEventListener("touchstart", resume);
            };
            document.addEventListener("click", resume);
            document.addEventListener("keydown", resume);
            document.addEventListener("touchstart", resume);
            if (ctx.state === "running") setBadge("on", "#8f8");
            else { gesturePending = true; setBadge("click page to enable", "#fc4"); }
        } else if (ctx.state === "running") {
            setBadge("on", "#8f8");
        } else {
            setBadge("click page to enable", "#fc4");
        }
        nextStart = 0; // re-anchor scheduling on format change
        chunks = [];
    }

    function onPcm(arrayBuf) {
        if (!ctx || !format) return;
        if (!clientAudible) return; // selector says browser-silent: don't even queue
        if (!(arrayBuf instanceof ArrayBuffer) || arrayBuf.byteLength < 4) {
            warn("skipping degenerate PCM chunk", arrayBuf && arrayBuf.byteLength);
            return;
        }
        if (arrayBuf.byteLength % 2 !== 0) { warn("odd PCM chunk", arrayBuf.byteLength); return; }
        var f32 = int16ToFloat32(arrayBuf);
        var framesPerChunk = f32.length / format.channels;
        var buf = ctx.createBuffer(format.channels, framesPerChunk, format.sampleRate);
        for (var c = 0; c < format.channels; c++) {
            var ch = buf.getChannelData(c);
            for (var i = 0; i < framesPerChunk; i++) ch[i] = f32[i * format.channels + c];
        }
        chunks.push(buf);
        totalMs += (framesPerChunk * 1000) / format.sampleRate;
        if (chunks.length > MAX_QUEUE) {
            var dropped = chunks.length - MAX_QUEUE;
            chunks.splice(0, dropped);
            nextStart = 0; // resync after drop
        }
        var now = ctx.currentTime * 1000;
        if (now - lastLogMs > 10000) {
            lastLogMs = now;
            log("streamed " + Math.round(totalMs / 1000) + " s, queue=" + chunks.length + ", ctx=" + ctx.state);
        }
        schedule();
    }

    function schedule() {
        if (!ctx || ctx.state !== "running") return;
        var t = ctx.currentTime;
        if (nextStart < t + 0.005) nextStart = t + LEAD_S; // (re)anchor with lead
        while (chunks.length > 0) {
            var b = chunks.shift();
            var src = ctx.createBufferSource();
            src.buffer = b;
            src.connect(gainNode || ctx.destination);
            src.start(nextStart);
            nextStart += b.duration;
        }
    }
    setInterval(schedule, 100); // watchdog: keeps playback flowing after underruns

    /* ---- WebSocket + VNC session gating (M4) ----
     * The audio WS exists only while a VNC session is up: ui.js fires
     * "aos:vnc-connected" (detail: {password}) / "aos:vnc-disconnected".
     * After the 101 the server issues a nonce challenge; we answer with
     * SHA-256(nonce + ":" + password) and only then does hello/PCM/commands
     * flow. Pending mute commands are deferred to the first post-auth text
     * frame (sending them on WS open would be consumed as the auth frame).
     */
    var wantAudio = false;     // a VNC session is up
    var authFailed = false;    // server rejected our digest — stop retrying
    var reconnectTimer = null;

    function stopReconnect() {
        if (reconnectTimer) {
            clearTimeout(reconnectTimer);
            reconnectTimer = null;
        }
    }

    function detachSocket() {
        stopReconnect();
        if (ws) {
            var s = ws;
            ws = null;
            // drop handlers first so a late onclose cannot trigger a retry
            s.onopen = s.onmessage = s.onerror = s.onclose = null;
            try { s.close(); } catch (e) { /* already gone */ }
        }
        chunks = [];
        authenticated = false;
    }

    function onVncConnected(ev) {
        var d = (ev && ev.detail) || {};
        if (typeof d.password === "string" && d.password !== "") {
            vncPassword = d.password;
        }
        wantAudio = true;
        authFailed = false;
        audioSupported = false;
        everSupported = false;
        audioUnavailable = false;
        setAudioUiVisible(false);
        stopReconnect();
        if (!vncPassword) {
            warn("aos:vnc-connected carried no password — cannot authenticate audio, staying detached");
            return;
        }
        if (ws && ws.readyState === 1) return; // already attached and up
        detachSocket(); // drop any half-open or stale socket, then re-attach
        connect();
    }

    function onVncDisconnected() {
        wantAudio = false;
        vncPassword = null; // never keep the password beyond the session
        audioSupported = false;
        everSupported = false;
        audioUnavailable = false;
        pendingMuteCmd = null;
        mode = null;
        phoneMuted = null;
        clientAudible = true;
        applyGain();
        detachSocket();
        setAudioUiVisible(false);
        log("VNC disconnected — audio detached");
    }

    function flushPendingMuteCmd() {
        if (!audioSupported || pendingMuteCmd === null) return;
        var on = pendingMuteCmd;
        pendingMuteCmd = null;
        log("flushing pending mute cmd (post-auth):", on);
        try { ws.send(JSON.stringify({ cmd: "mute", on: on })); }
        catch (e) { warn("failed to flush pending mute cmd:", e); }
    }

    function answerAuth(nonce) {
        if (typeof nonce !== "string" || nonce.length === 0) {
            warn("auth_required without a usable nonce");
            return;
        }
        var digest;
        try {
            digest = sha256Hex(nonce + ":" + vncPassword);
        } catch (e) {
            warn("SHA-256 failed:", e);
            return;
        }
        log("answering auth challenge");
        try {
            ws.send(JSON.stringify({ cmd: "auth", digest: digest }));
        } catch (e) {
            warn("failed to send auth digest:", e);
        }
    }

    function connect() {
        if (!vncPassword) return; // nothing to authenticate with
        try {
            ws = new WebSocket(wsUrl);
        } catch (e) {
            warn("WebSocket constructor failed:", e);
            setBadge("error", "#f88");
            return;
        }
        ws.binaryType = "arraybuffer";
        authenticated = false;
        ws.onopen = function () {
            log("WS open — awaiting auth challenge");
            setBadge("authenticating…", "#fc4");
        };
        ws.onmessage = function (ev) {
            if (typeof ev.data === "string") {
                var msg;
                try { msg = JSON.parse(ev.data); }
                catch (e) { warn("bad JSON from device:", ev.data); return; }
                if (!msg || typeof msg !== "object") return;
                if (msg.type === "auth_required") {
                    answerAuth(msg.nonce);
                    return;
                }
                if (msg.type === "auth_failed") {
                    // wrong password (or server mismatch): retrying with the
                    // same VNC password cannot help — stop and keep audio off
                    authFailed = true;
                    setAudioUiVisible(false);
                    warn("device rejected our auth digest — audio stays off");
                    return;
                }
                if (!authenticated) {
                    // first text frame after the auth answer: we're in (hello)
                    authenticated = true;
                }
                if (msg.type === "mute") {
                    // device reports the actual phone-mute state (authoritative);
                    // ignore if audio is not supported on this device.
                    if (!audioSupported) return;
                    phoneMuted = !!msg.on;
                    if (mode === null) {
                        // nothing chosen/saved yet: light up the segment that
                        // matches reality (browser side defaults to audible)
                        var inferred = phoneMuted
                            ? (clientAudible ? "client" : "mute")
                            : (clientAudible ? "both" : "phone");
                        applyMode(inferred, false, false);
                    }
                    renderCtrl();
                    log("phone-mute state from device:", phoneMuted);
                    return;
                }
                onFormat(msg);
            } else {
                if (!authenticated) return; // binary pre-auth: never expected
                onPcm(ev.data);
            }
        };
        ws.onclose = function (ev) {
            log("WS closed", ev.code, ev.reason);
            chunks = [];
            if (!wantAudio || audioUnavailable || authFailed) return;
            if (!everSupported) {
                // Audio WS closed/refused before ever confirming supported:true
                // (e.g. audio disabled in settings) — keep UI hidden, don't nag.
                setAudioUiVisible(false);
                return;
            }
            setBadge("disconnected — retry in 5 s", "#f88");
            reconnectTimer = setTimeout(connect, 5000);
        };
        ws.onerror = function () { warn("WS error"); };
    }

    document.addEventListener("aos:vnc-connected", onVncConnected);
    document.addEventListener("aos:vnc-disconnected", onVncDisconnected);
})();