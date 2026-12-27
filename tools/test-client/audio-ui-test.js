/*
 * Headless smoke test for noVNC/app/aos-audio.js (VNC-gating + auth + 4-mode
 * output selector). Shims just enough DOM / WebSocket / Web Audio to drive the
 * IIFE and assert:
 *   1. no WebSocket before a VNC session exists (aos:vnc-connected gates it)
 *   2. after aos:vnc-connected{password}: WS to the audio port; nothing sent
 *      until the server's auth_required challenge arrives
 *   3. the auth answer is {"cmd":"auth","digest":SHA-256(nonce+":"+password)}
 *      — cross-checked against node crypto
 *   4. hello(supported) -> AudioContext + gain=1 (browser defaults audible)
 *   5. {"type":"mute",on:false} broadcast -> "both" segment inferred, no cmd sent
 *   6. PCM chunks queue while audible
 *   7. click "client" -> sends {"cmd":"mute","on":true}, gain stays 1, persisted
 *   8. click "phone"  -> sends {"cmd":"mute","on":false}, gain 0, no queuing
 *   9. reload with saved mode "client": segment pre-selected BEFORE any WS;
 *      the pending cmd is NOT sent on open (pre-auth frames are rejected by
 *      the server) but flushed as the first post-auth text frame; the device
 *      state broadcast does not override the saved selection
 *  10. aos:vnc-disconnected tears the socket down and clears the password;
 *      a fresh aos:vnc-connected re-attaches
 *
 * Mode semantics (applyMode): clientAudible = mode in {both, client};
 * device mute = mode in {mute, client}.
 */
"use strict";
const fs = require("fs");
const crypto = require("crypto");

const CODE = fs.readFileSync(process.argv[2] || "noVNC/app/aos-audio.js", "utf8");
const PASSWORD = "test-pw-123";
const NONCE = "0123456789abcdef0123456789abcdef";
const EXPECT_DIGEST = crypto.createHash("sha256")
    .update(NONCE + ":" + PASSWORD, "utf8").digest("hex");

let failures = 0;
function check(name, cond, extra) {
    if (cond) console.log("  ok  " + name);
    else { failures++; console.log("  FAIL " + name + (extra !== undefined ? "  [" + JSON.stringify(extra) + "]" : "")); }
}

/* ---------- shims (fresh per eval pass so stale listeners cannot fire) ---- */
let wsInstances = [];
let ctxInstances = [];
let gainNodes = [];
let body = null;
let listeners = null;

function makeEl(tag) {
    const el = {
        tag, children: [], parentNode: null, textContent: "", title: "", id: "",
        style: { cssText: "", setProperty() {} },
        _handlers: {},
        appendChild(c) { c.parentNode = el; el.children.push(c); return c; },
        addEventListener(t, fn) { (el._handlers[t] = el._handlers[t] || []).push(fn); },
        removeEventListener() {},
        click() { (el._handlers.click || []).forEach(fn => fn()); },
    };
    return el;
}

function FakeWebSocket(url) {
    this.url = url;
    this.readyState = 0;
    this.sent = [];
    this.closed = false;
    this.binaryType = "";
    wsInstances.push(this);
}
FakeWebSocket.prototype.send = function (d) { this.sent.push(d); };
FakeWebSocket.prototype.close = function () { this.closed = true; this.readyState = 3; };

function FakeAudioContext(opts) {
    this.opts = opts;
    this.state = "running";
    this.currentTime = 0;
    this.destination = { tag: "destination" };
    this.buffersCreated = 0;
    ctxInstances.push(this);
}
FakeAudioContext.prototype.resume = function () { this.state = "running"; return Promise.resolve(); };
FakeAudioContext.prototype.createGain = function () {
    const g = { gain: { value: 1 }, connect() {}, tag: "gain" };
    gainNodes.push(g);
    return g;
};
FakeAudioContext.prototype.createBuffer = function (ch, frames, sr) {
    this.buffersCreated++;
    return {
        numberOfChannels: ch, length: frames, sampleRate: sr,
        duration: frames / sr,
        getChannelData: () => new Float32Array(frames),
    };
};
FakeAudioContext.prototype.createBufferSource = function () {
    return { buffer: null, connect() {}, start() {} };
};

function resetShims() {
    wsInstances = []; ctxInstances = []; gainNodes = [];
    body = makeEl("body");
    listeners = {};
    global.document = {
        body,
        createElement: makeEl,
        addEventListener(t, fn) { (listeners[t] = listeners[t] || []).push(fn); },
        removeEventListener() {},
    };
    global.window = {
        location: { search: "?host=192.168.0.64&port=5900", hostname: "192.168.0.64", port: "5800" },
        AudioContext: FakeAudioContext,
    };
    global.WebSocket = FakeWebSocket;
}
const store = {};
global.localStorage = {
    getItem: k => (k in store ? store[k] : null),
    setItem: (k, v) => { store[k] = String(v); },
};

function fire(type, detail) {
    (listeners[type] || []).forEach(fn => fn({ detail }));
}

// find the created segments (buttons with textContent in MODES)
const MODES = ["mute", "phone", "both", "client"];
function findSegs() {
    const out = {};
    for (const el of body.children) {
        if (el.tag !== "div") continue;
        for (const row of el.children) {
            for (const c of row.children) {
                if (c.tag === "button" && MODES.includes(c.textContent)) out[c.textContent] = c;
            }
        }
    }
    return out;
}
function activeSegs() {
    const s = findSegs();
    return MODES.filter(m => s[m] && s[m].style.background === "#3f83f8");
}

/* ---------- pass 1: fresh load, gated on a VNC session ------------------- */
console.log("== pass 1: fresh load (no saved mode, VNC-gated) ==");
resetShims();
eval(CODE);

check("no WS before aos:vnc-connected", wsInstances.length === 0, wsInstances.length);

// connect without a password: cannot authenticate -> must stay detached
fire("aos:vnc-connected", {});
check("no WS when the event carries no password", wsInstances.length === 0, wsInstances.length);

fire("aos:vnc-connected", { password: PASSWORD });
const ws = wsInstances[0];
check("WS constructed to audio port on aos:vnc-connected",
    ws && ws.url === "ws://192.168.0.64:5901/", ws && ws.url);

let segs = findSegs();
check("4 segments rendered", MODES.every(m => segs[m]), Object.keys(segs));
check("nothing selected initially", activeSegs().length === 0, activeSegs());

// open + challenge
ws.readyState = 1;
ws.onopen();
check("no cmd sent on open (nothing pending, pre-auth anyway)", ws.sent.length === 0, ws.sent);

// server challenge -> auth answer (cross-checked against node crypto)
ws.onmessage({ data: JSON.stringify({ type: "auth_required", nonce: NONCE }) });
check("auth answer sent in response to the challenge", ws.sent.length === 1, ws.sent);
const authMsg = ws.sent[0] ? JSON.parse(ws.sent[0]) : {};
check("auth frame is {cmd:auth, digest:SHA-256(nonce:password)}",
    authMsg.cmd === "auth" && authMsg.digest === EXPECT_DIGEST,
    { got: authMsg.digest, want: EXPECT_DIGEST });

// pre-auth anything else must not produce sends (binary pre-auth is ignored)
ws.onmessage({ data: new ArrayBuffer(1920) });
check("pre-auth binary ignored (no buffer created)", ctxInstances.length === 0, ctxInstances.length);

// hello frame -> audio context
ws.onmessage({ data: JSON.stringify({ type: "hello", supported: true, codec: "pcm", sampleRate: 48000, channels: 2, bits: 16 }) });
const ctx = ctxInstances[0];
check("AudioContext created on hello", !!ctx);
check("gain starts at 1 (browser audible)", gainNodes[0] && gainNodes[0].gain.value === 1,
    gainNodes.map(g => g.gain.value));

// device says phone live -> infer "both"
ws.onmessage({ data: JSON.stringify({ type: "mute", on: false }) });
check("inferred 'both' from device state", activeSegs().join() === "both", activeSegs());
check("inference sent no command", ws.sent.length === 1, ws.sent);

// PCM while audible -> queued/created buffers
const pcm = new ArrayBuffer(1920); // 480 frames stereo s16 = 20ms
ws.onmessage({ data: pcm });
check("PCM consumed while audible", ctx.buffersCreated >= 1, ctx.buffersCreated);

// click "client": phone muted + browser ON (gain stays 1) — sent directly (authenticated)
segs.client.click();
check("click client -> {cmd:mute,on:true} sent",
    ws.sent[ws.sent.length - 1] === JSON.stringify({ cmd: "mute", on: true }), ws.sent);
check("client persisted", store["aos-audio-mode-192.168.0.64"] === "client", store);
check("gain stays 1 in client mode (browser audible)", gainNodes[0].gain.value === 1, gainNodes.map(g => g.gain.value));
check("'client' segment now active", activeSegs().join() === "client", activeSegs());
const before = ctx.buffersCreated;
ws.onmessage({ data: pcm });
check("PCM still queued in client mode", ctx.buffersCreated === before + 1, { before, after: ctx.buffersCreated });

// click "phone": device live + browser OFF (gain 0, no queuing)
segs.phone.click();
check("click phone -> {cmd:mute,on:false} sent",
    ws.sent[ws.sent.length - 1] === JSON.stringify({ cmd: "mute", on: false }), ws.sent);
check("phone persisted", store["aos-audio-mode-192.168.0.64"] === "phone", store);
check("gain dropped to 0 in phone mode (browser silent)", gainNodes[0].gain.value === 0, gainNodes.map(g => g.gain.value));
const before2 = ctx.buffersCreated;
ws.onmessage({ data: pcm });
check("PCM NOT queued while browser-silent", ctx.buffersCreated === before2, { before: before2, after: ctx.buffersCreated });

/* ---------- pass 2: reload with saved mode "client" ---------------------- */
console.log("== pass 2: reload with saved mode 'client' ==");
store["aos-audio-mode-192.168.0.64"] = "client"; // deterministic: pass 1 ended on "phone"
resetShims();
eval(CODE);

let segs2 = findSegs();
check("saved mode pre-selects segment before any WS exists",
    activeSegs().join() === "client" && wsInstances.length === 0,
    { active: activeSegs(), ws: wsInstances.length });

fire("aos:vnc-connected", { password: PASSWORD });
const ws2 = wsInstances[0];
ws2.readyState = 1;
ws2.onopen();
check("pending cmd NOT sent on open (server rejects pre-auth commands)",
    ws2.sent.length === 0, ws2.sent);

ws2.onmessage({ data: JSON.stringify({ type: "auth_required", nonce: NONCE }) });
check("auth answer sent", ws2.sent.length === 1 && JSON.parse(ws2.sent[0]).digest === EXPECT_DIGEST, ws2.sent);

// first post-auth text frame (hello) flushes the pending mute cmd
ws2.onmessage({ data: JSON.stringify({ type: "hello", supported: true, codec: "pcm", sampleRate: 48000, channels: 2, bits: 16 }) });
check("pending cmd flushed as first post-auth text frame",
    ws2.sent.length === 2 && ws2.sent[1] === JSON.stringify({ cmd: "mute", on: true }), ws2.sent);

// device confirms muted state; segment must stay "client" (not re-inferred)
ws2.onmessage({ data: JSON.stringify({ type: "mute", on: true }) });
check("state broadcast keeps saved 'client' selection", activeSegs().join() === "client", activeSegs());

/* ---------- pass 3: disconnect tears down, reconnect re-attaches --------- */
console.log("== pass 3: VNC disconnect/reconnect lifecycle ==");
fire("aos:vnc-disconnected");
check("socket closed on aos:vnc-disconnected", ws2.closed === true, { closed: ws2.closed });

// a late onclose from the old socket must NOT schedule a retry
const wsCountBefore = wsInstances.length;
ws2.onclose && ws2.onclose({ code: 1006 });
check("torn-down socket does not schedule reconnect", wsInstances.length === wsCountBefore, wsInstances.length);

fire("aos:vnc-connected", { password: PASSWORD });
check("reconnect creates a fresh WS", wsInstances.length === wsCountBefore + 1, wsInstances.length);

console.log(failures === 0 ? "\nALL CHECKS PASSED" : "\n" + failures + " CHECK(S) FAILED");
process.exit(failures === 0 ? 0 : 1);