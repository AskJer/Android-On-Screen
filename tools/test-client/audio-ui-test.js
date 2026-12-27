/*
 * Headless smoke test for noVNC/app/aos-audio.js (4-mode output selector).
 * Shims just enough DOM / WebSocket / Web Audio to drive the IIFE and assert:
 *   1. selector renders 4 segments + badge, nothing chosen initially
 *   2. hello(supported) -> AudioContext + gain=1 (browser defaults audible)
 *   3. {"type":"mute",on:false} broadcast -> "both" segment inferred, no cmd sent
 *   4. PCM chunks queue while audible
 *   5. click "client" -> sends {"cmd":"mute","on":true}, gain stays 1 (browser plays), persisted
 *   6. click "phone"  -> sends {"cmd":"mute","on":false}, gain 0 (browser silent), no queuing
 *   7. reload with saved mode "client" -> segment pre-selected, cmd queued pre-open, flushed on open;
 *      device state broadcast does not override the saved selection
 *
 * Mode semantics (applyMode): clientAudible = mode in {both, client};
 * device mute = mode in {mute, client}.
 */
"use strict";
const fs = require("fs");

const CODE = fs.readFileSync(process.argv[2] || "noVNC/app/aos-audio.js", "utf8");

let failures = 0;
function check(name, cond, extra) {
    if (cond) console.log("  ok  " + name);
    else { failures++; console.log("  FAIL " + name + (extra !== undefined ? "  [" + JSON.stringify(extra) + "]" : "")); }
}

/* ---------- shims ---------- */
const listeners = {}; // doc-level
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
const body = makeEl("body");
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
const store = {};
global.localStorage = {
    getItem: k => (k in store ? store[k] : null),
    setItem: (k, v) => { store[k] = String(v); },
};

let wsInstances = [];
function FakeWebSocket(url) {
    this.url = url;
    this.readyState = 0;
    this.sent = [];
    this.binaryType = "";
    wsInstances.push(this);
}
FakeWebSocket.prototype.send = function (d) { this.sent.push(d); };
global.WebSocket = FakeWebSocket;

let ctxInstances = [];
let gainNodes = [];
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

/* ---------- load the script ---------- */
console.log("== pass 1: fresh load (no saved mode) ==");
eval(CODE);

const ws = wsInstances[0];
check("WS constructed to audio port", ws && ws.url === "ws://192.168.0.64:5901/", ws && ws.url);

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
let segs = findSegs();
check("4 segments rendered", MODES.every(m => segs[m]), Object.keys(segs));
check("nothing selected initially", activeSegs().length === 0, activeSegs());

// open WS
ws.readyState = 1;
ws.onopen();
check("no cmd sent on open (nothing pending)", ws.sent.length === 0, ws.sent);

// hello frame -> audio context
ws.onmessage({ data: JSON.stringify({ type: "hello", supported: true, codec: "pcm", sampleRate: 48000, channels: 2, bits: 16 }) });
const ctx = ctxInstances[0];
check("AudioContext created on hello", !!ctx);
check("gain starts at 1 (browser audible)", gainNodes[0] && gainNodes[0].gain.value === 1,
    gainNodes.map(g => g.gain.value));

// device says phone live -> infer "both"
ws.onmessage({ data: JSON.stringify({ type: "mute", on: false }) });
check("inferred 'both' from device state", activeSegs().join() === "both", activeSegs());
check("inference sent no command", ws.sent.length === 0, ws.sent);

// PCM while audible -> queued/created buffers
const pcm = new ArrayBuffer(1920); // 480 frames stereo s16 = 20ms
ws.onmessage({ data: pcm });
check("PCM consumed while audible", ctx.buffersCreated >= 1, ctx.buffersCreated);

// click "client": phone muted + browser ON (gain stays 1)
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

/* ---------- pass 2: reload with saved mode "client" ---------- */
console.log("== pass 2: reload with saved mode 'client' ==");
store["aos-audio-mode-192.168.0.64"] = "client"; // deterministic: pass 1 ended on "phone"
wsInstances = []; ctxInstances = []; gainNodes = []; body.children.length = 0;
eval(CODE);
const ws2 = wsInstances[0];
check("saved mode pre-selects segment before WS open", activeSegs().join() === "client", activeSegs());
ws2.readyState = 1;
ws2.onopen();
check("pending cmd flushed on open",
    ws2.sent[0] === JSON.stringify({ cmd: "mute", on: true }), ws2.sent);
// device confirms muted state; segment must stay "client" (not re-inferred)
ws2.onmessage({ data: JSON.stringify({ type: "mute", on: true }) });
check("state broadcast keeps saved 'client' selection", activeSegs().join() === "client", activeSegs());

console.log(failures === 0 ? "\nALL CHECKS PASSED" : "\n" + failures + " CHECK(S) FAILED");
process.exit(failures === 0 ? 0 : 1);
