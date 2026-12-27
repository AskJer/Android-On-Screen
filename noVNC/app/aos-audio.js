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
        // (RFB 5900 -> HTTP 5800), so invert to recover the VNC port.
        var httpPort = parseInt(window.location.port, 10) || (80 - 100);
        vncPort = httpPort + 100;
    }
    var wsPort = vncPort + 1;
    var wsUrl = "ws://" + host + ":" + wsPort + "/";
    log("page host=" + host + " vncPort=" + vncPort + " -> audio ws " + wsUrl);

    /* ---- status badge ---- */
    var badge = document.createElement("div");
    badge.id = "aos-audio-badge";
    badge.style.cssText = "position:fixed;bottom:8px;right:8px;z-index:9999;" +
        "background:rgba(0,0,0,.65);color:#eee;font:12px monospace;" +
        "padding:4px 8px;border-radius:4px;pointer-events:none;";
    function setBadge(text, color) {
        badge.textContent = "audio: " + text;
        badge.style.color = color || "#eee";
    }
    function ensureBadge() {
        if (!document.body) { setTimeout(ensureBadge, 200); return; }
        if (!badge.parentNode) document.body.appendChild(badge);
    }
    ensureBadge();
    setBadge("connecting…", "#fc4");

    /* ---- audio output selector (M5B+) ---- */
    var MODES = ["mute", "phone", "both", "client"];
    var MODE_HINTS = {
        mute: "silence both the phone and the browser",
        phone: "play on the phone only",
        both: "play on the phone and the browser",
        client: "silence the phone, play in the browser"
    };
    var STORE_KEY = "aos-audio-mode-" + host;
    var mode = null;           // null = not chosen yet (inferred from device state)
    var clientAudible = true;  // browser playback gate (master gain)
    var pendingMuteCmd = null; // device-mute command to flush once the WS opens
    var phoneMuted = null;     // null = unknown until the device tells us
    var segBtns = {};

    var ctrl = document.createElement("div");
    ctrl.id = "aos-audio-ctrl";
    ctrl.style.cssText = "position:fixed;bottom:40px;right:8px;z-index:9999;" +
        "background:rgba(0,0,0,.65);border:1px solid #444;border-radius:6px;" +
        "padding:4px 6px;font:12px monospace;color:#bbb;user-select:none;";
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
        if (ws && ws.readyState === 1) {
            log("sending mute cmd", { cmd: "mute", on: on });
            ws.send(JSON.stringify({ cmd: "mute", on: on }));
        } else {
            pendingMuteCmd = on; // flushed on WS open; the device also
                                 // broadcasts its state to everyone on join
        }
    }
    /*
     * Apply an output mode.
     *   sendCmd — queue/send the device-mute half now (or on WS open)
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
            try { localStorage.setItem(STORE_KEY, m); } catch (e) { /* private mode */ }
        }
        if (!clientAudible) chunks = []; // drop queued audio immediately
        applyGain();
        renderCtrl();
        var devMute = (m === "mute" || m === "client");
        if (sendCmd) sendMuteCmd(devMute);
        log("mode ->", m, "(phone " + (devMute ? "muted" : "live") +
            ", browser " + (clientAudible ? "on" : "off") + ")");
    }
    ensureCtrl();
    renderCtrl();
    var savedMode = null;
    try { savedMode = localStorage.getItem(STORE_KEY); } catch (e) { /* private mode */ }
    if (savedMode && MODES.indexOf(savedMode) >= 0) {
        log("restoring saved output mode:", savedMode);
        applyMode(savedMode, true, false);
    }

    /* ---- audio pipeline state ---- */
    var ctx = null;            // AudioContext
    var gainNode = null;       // master gain: output-selector browser-side gate
    var format = null;         // {sampleRate, channels, bits}
    var ws = null;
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
            format = null;
            chunks = [];
            setBadge("muted (device not capturing)", "#f88");
            return;
        }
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

    /* ---- WebSocket ---- */
    function connect() {
        try {
            ws = new WebSocket(wsUrl);
        } catch (e) {
            warn("WebSocket constructor failed:", e);
            setBadge("error", "#f88");
            return;
        }
        ws.binaryType = "arraybuffer";
        ws.onopen = function () {
            log("WS open");
            setBadge("waiting for format…", "#fc4");
            if (pendingMuteCmd !== null) {
                var on = pendingMuteCmd;
                pendingMuteCmd = null;
                log("flushing pending mute cmd:", on);
                try { ws.send(JSON.stringify({ cmd: "mute", on: on })); }
                catch (e) { warn("failed to flush pending mute cmd:", e); }
            }
        };
        ws.onmessage = function (ev) {
            if (typeof ev.data === "string") {
                var msg;
                try { msg = JSON.parse(ev.data); }
                catch (e) { warn("bad JSON from device:", ev.data); return; }
                if (msg && msg.type === "mute") {
                    // device reports the actual phone-mute state (authoritative)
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
                onPcm(ev.data);
            }
        };
        ws.onclose = function (ev) {
            log("WS closed", ev.code, ev.reason);
            setBadge("disconnected — retry in 5 s", "#f88");
            chunks = [];
            setTimeout(connect, 5000);
        };
        ws.onerror = function () { warn("WS error"); };
    }
    connect();
})();