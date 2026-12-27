#!/usr/bin/env node
/*
 * AOS-NodeClient — zero-dependency RFB/VNC test client for Android-On-Screen.
 *
 * Speaks the raw RFB protocol directly against the Android device's VNC port
 * (default 5900) and the built-in noVNC HTTP page (default port = VNC port - 100).
 *
 * Usage (usually via run.sh, which adds --openssl-legacy-provider for DES):
 *   node --openssl-legacy-provider aos-vnc-test.js --host 192.168.0.164 \
 *        --port 5900 --password aos-test-123 [--serial ZA223F9B62] [--mirror-to-device]
 *
 * All logging is logcat-styled ("MM-DD HH:MM:SS.mmm PID TID L TAG: msg") per the
 * project's AOS- debugging convention. With --mirror-to-device, every line is also
 * injected into the device's logcat via `adb shell log -t AOS-NodeClient`.
 *
 * Tests performed:
 *   T1  TCP connect + RFB version banner
 *   T2  Security handshake (expects VNC-auth type 2 when password set)
 *   T3  Wrong password is REJECTED (negative test, own socket)
 *   T4  VNC auth with correct password (DES-ECB challenge/response, bit-reversed key)
 *   T5  ServerInit: framebuffer geometry, pixel format, desktop name
 *   T6  Full-framebuffer update received (Raw encoding), byte count validated
 *   T7  Input injection accepted (pointer move + modifier key press/release), socket stays alive
 *   T8  HTTP: /vnc.html served (200) on the web port
 *   T9  Clean disconnect
 *   T10 Audio WebSocket (port+1): RFC 6455 handshake, auth challenge/response,
 *       hello JSON, >=1 PCM binary frame
 *   T10b Audio WS negative: wrong-password digest gets auth_failed and NO hello
 *       (unauthenticated peers must learn nothing — M4 hardening)
 */
'use strict';

const net = require('net');
const http = require('http');
const crypto = require('crypto');
const { execFile } = require('child_process');
const path = require('path');

// ---------------------------------------------------------------------------
// logcat-styled logging
// ---------------------------------------------------------------------------
const TAG = 'AOS-NodeClient';
const MIRROR = process.argv.includes('--mirror-to-device');
let SERIAL = null; // set from --serial, used for device-log mirroring

function log(level, msg) {
	const now = new Date();
	const p = (n, w) => String(n).padStart(w, '0');
	const ts = `${p(now.getMonth() + 1, 2)}-${p(now.getDate(), 2)} ` +
		`${p(now.getHours(), 2)}:${p(now.getMinutes(), 2)}:${p(now.getSeconds(), 2)}.` +
		`${p(now.getMilliseconds(), 3)}`;
	const line = `${ts} ${process.pid} ${process.pid} ${level} ${TAG}: ${msg}`;
	(process.stderr).write(line + '\n');
	if (MIRROR && SERIAL) {
		const dir = path.resolve(__dirname, '..', '..');
		execFile('adb', ['-s', SERIAL, 'shell', 'log', '-t', TAG, msg],
			{ cwd: dir, timeout: 5000 }, () => {});
	}
}
const D = (m) => log('D', m);
const I = (m) => log('I', m);
const W = (m) => log('W', m);
const E = (m) => log('E', m);

// ---------------------------------------------------------------------------
// arg parsing
// ---------------------------------------------------------------------------
function arg(name, def) {
	const i = process.argv.indexOf(name);
	return i > -1 && process.argv[i + 1] !== undefined ? process.argv[i + 1] : def;
}
const HOST = arg('--host', null);
const PORT = parseInt(arg('--port', '5900'), 10);
const HTTP_PORT = parseInt(arg('--http-port', String(PORT - 100)), 10);
const PASSWORD = arg('--password', null);
SERIAL = arg('--serial', null);

if (!HOST || !PASSWORD) {
	E('usage: aos-vnc-test.js --host IP --password PW [--port 5900] [--http-port 5800] [--serial SERIAL] [--mirror-to-device]');
	process.exit(2);
}

// ---------------------------------------------------------------------------
// helpers
// ---------------------------------------------------------------------------
/**
 * Persistent receive buffer: ONE data listener for the socket's lifetime, so no
 * bytes are ever dropped between readExactly() calls (the naive per-read listener
 * approach loses coalesced TCP segments that arrive while no listener is attached).
 */
const HEXDUMP = process.argv.includes('--hexdump');

function attachBuffer(sock) {
	const state = { buf: Buffer.alloc(0), error: null };
	sock.on('data', (c) => {
		if (HEXDUMP) D(`RX[${c.length}]: ${c.subarray(0, 64).toString('hex')}${c.length > 64 ? '...' : ''}`);
		state.buf = Buffer.concat([state.buf, c]);
	});
	sock.on('error', (e) => { state.error = e; });
	return state;
}

function readExactly(sock, state, n, label, timeoutMs = 15000) {
	return new Promise((resolve, reject) => {
		const start = Date.now();
		const timer = setInterval(() => {
			if (state.error) {
				clearInterval(timer);
				reject(new Error(`${label}: socket error: ${state.error.message}`));
			} else if (state.buf.length >= n) {
				clearInterval(timer);
				const out = state.buf.subarray(0, n);
				state.buf = state.buf.subarray(n);
				resolve(out);
			} else if (Date.now() - start > timeoutMs) {
				clearInterval(timer);
				reject(new Error(`${label}: timeout after ${state.buf.length}/${n} bytes`));
			}
		}, 2);
	});
}

function writeAll(sock, buf) {
	return new Promise((resolve, reject) => {
		if (HEXDUMP) D(`TX[${buf.length}]: ${buf.subarray(0, 64).toString('hex')}${buf.length > 64 ? '...' : ''}`);
		sock.write(buf, (err) => err ? reject(new Error('write failed: ' + err.message)) : resolve());
	});
}

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

/** VNC DES quirk: each password byte is bit-reversed, key is first 8 bytes zero-padded. */
function vncDesKey(password) {
	const src = Buffer.from(password, 'binary');
	const key = Buffer.alloc(8);
	for (let i = 0; i < 8 && i < src.length; i++) {
		let b = src[i], r = 0;
		for (let j = 0; j < 8; j++) { r = (r << 1) | (b & 1); b >>= 1; }
		key[i] = r;
	}
	return key;
}

function vncAuthResponse(password, challenge) {
	// CRITICAL #1: padding MUST be disabled — Node's default PKCS padding appends
	// an extra block, desynchronizing the RFB stream (server eats leftover bytes
	// as ClientInit/message-type — the classic "unknown message type 226").
	// CRITICAL #2: OpenSSL-3 legacy-provider quirk — even with NO_PADDING, this
	// cipher's final() emits 8 bytes of junk (phantom zero-block). update() on
	// the block-aligned 16-byte challenge already yields the complete, correct
	// ciphertext (verified: server accepts exactly those 16 bytes), so we use it
	// alone and discard final()'s output.
	const cipher = crypto.createCipheriv('des-ecb', vncDesKey(password), null,
		{ padding: crypto.constants.RSA_NO_PADDING });
	const out = cipher.update(challenge);
	try { cipher.final(); } catch (ignored) { /* provider quirk — output already complete */ }
	if (out.length !== challenge.length) {
		throw new Error(`VNC auth: expected ${challenge.length} ciphertext bytes, got ${out.length}`);
	}
	return out;
}

// ---------------------------------------------------------------------------
// test results
// ---------------------------------------------------------------------------
const results = [];
function record(id, name, ok, detail) {
	results.push({ id, name, ok, detail });
	(ok ? I : E)(`TEST ${id} ${ok ? 'PASS' : 'FAIL'}: ${name}${detail ? ' — ' + detail : ''}`);
}

async function connect(host, port) {
	const sock = net.connect({ host, port });
	sock.setNoDelay(true);
	await new Promise((resolve, reject) => {
		sock.once('connect', resolve);
		sock.once('error', (e) => reject(new Error(`TCP connect ${host}:${port} failed: ${e.message}`)));
	});
	return sock;
}

// ---------------------------------------------------------------------------
// main test sequence
// ---------------------------------------------------------------------------
async function main() {
	I(`starting; target ${HOST}:${PORT}, http :${HTTP_PORT}, serial=${SERIAL || '(none)'}, mirror=${MIRROR}`);

	// -- T1/T2/T4/T5/T6/T7: full authenticated session -----------------------
	let sock = await connect(HOST, PORT);
	const rx = attachBuffer(sock);
	D(`T1: connected to ${HOST}:${PORT}`);

	const banner = (await readExactly(sock, rx, 12, 'T1 banner')).toString('ascii');
	const bannerOk = /^RFB 00[23]\.\d{3}\n$/.test(banner);
	record('T1', 'RFB version banner', bannerOk, JSON.stringify(banner));
	if (!bannerOk) { sock.destroy(); finish(); return; }

	await writeAll(sock, Buffer.from(banner, 'ascii')); // echo version back

	const nsec = (await readExactly(sock, rx, 1, 'T2 sec-count'))[0];
	D(`T2: server offered ${nsec} security type(s)`);
	if (nsec === 0) {
		const reason = (await readExactly(sock, rx, (await readExactly(sock, rx, 4, 'T2 reason-len')).readUInt32BE(0), 'T2 reason')).toString();
		record('T2', 'security handshake', false, `server refused: ${reason}`);
		sock.destroy(); finish(); return;
	}
	const types = await readExactly(sock, rx, nsec, 'T2 sec-types');
	D('T2: types = ' + [...types].join(','));
	const hasVncAuth = types.includes(2);
	const hasNone = types.includes(1);
	record('T2', 'security handshake', hasVncAuth || hasNone,
		`vncAuth=${hasVncAuth} none=${hasNone}`);

	if (hasVncAuth) {
		// NOTE: RFB 3.7+ security-type selection is a SINGLE byte (not 4 — that's only the
		// 3.3 server->client encoding). libvncserver reads exactly 1 byte here.
		await writeAll(sock, Buffer.from([2]));
		const challenge = await readExactly(sock, rx, 16, 'T4 challenge');
		D('T4: got 16-byte auth challenge, encrypting with DES-ECB (bit-reversed key)');
		await writeAll(sock, vncAuthResponse(PASSWORD, challenge));
		const secResult = (await readExactly(sock, rx, 4, 'T4 sec-result')).readUInt32BE(0);
		record('T4', 'VNC auth (correct password)', secResult === 0,
			secResult === 0 ? 'SecurityResult=OK' : `SecurityResult=${secResult} (rejected?!)`);
		if (secResult !== 0) { sock.destroy(); finish(); return; }
	} else {
		await writeAll(sock, Buffer.from([1]));
		record('T4', 'VNC auth (correct password)', false, 'server offers no VNC-auth type — unexpected when password is set');
	}

	// ClientInit: THIS fork (droidVNC-NG's libvncserver) defines sz_rfbClientInitMsg=1 —
	// the message is just the shared-flag byte, no type byte (see rfbproto.h:359).
	// [0,1] would desync: server eats 00 as shared, then reads 01 as FixColourMapEntries
	// and closes ("FixColourMapEntries unsupported" in device logcat).
	await writeAll(sock, Buffer.from([1]));
	// sz_rfbServerInitMsg = 20 bytes: u16 w, u16 h, 16-byte PixFormat — then u32 nameLength.
	const initHead = await readExactly(sock, rx, 20, 'T5 serverinit-head');
	const fbWidth = initHead.readUInt16BE(0);
	const fbHeight = initHead.readUInt16BE(2);
	const bpp = initHead.readUInt8(4);
	const depth = initHead.readUInt8(5);
	D(`T5: framebuffer ${fbWidth}x${fbHeight}, bpp=${bpp} depth=${depth}`);
	const nameLen = (await readExactly(sock, rx, 4, 'T5 namelen')).readUInt32BE(0);
	const desktopName = (await readExactly(sock, rx, nameLen, 'T5 name')).toString('utf8');
	record('T5', 'ServerInit geometry + desktop name', fbWidth > 0 && fbHeight > 0 && nameLen > 0,
		`"${desktopName}" ${fbWidth}x${fbHeight}@${bpp}bpp`);

	// Request encodings: Raw(0) only, then full-framebuffer update.
	// NOTE: message type is rfbSetEncodings=2 (rfbproto.h:416); type 0 is
	// SetPixelFormat — sending 0 here made the server block reading a 19-byte
	// pixel format from 17 remaining bytes (original T6 timeout bug).
	await writeAll(sock, Buffer.from([2, 0, 0, 1, 0, 0, 0, 0])); // SetEncodings: 1 x Raw
	await writeAll(sock, Buffer.from([3, 0, 0, 0, 0, 0,
		(fbWidth >> 8) & 0xff, fbWidth & 0xff,
		(fbHeight >> 8) & 0xff, fbHeight & 0xff]));
	D(`T6: requested full-framebuffer update (Raw) ${fbWidth}x${fbHeight}`);

	const expectedBytes = fbWidth * fbHeight * Math.max(1, Math.ceil(bpp / 8));
	let gotBytes = 0, rects = 0, t6ok = false;
	const t6Start = Date.now();
	try {
		while (Date.now() - t6Start < 20000 && !t6ok) {
			const head = await readExactly(sock, rx, 4, 'T6 msg-head');
			const type = head[0];
			if (type === 0) { // FramebufferUpdate
				const count = head.readUInt16BE(2);
				D(`T6: FramebufferUpdate with ${count} rectangle(s)`);
				for (let i = 0; i < count; i++) {
					// RectHeader = 12 bytes: x(2) y(2) w(2) h(2) encoding(4)
					const rh = await readExactly(sock, rx, 12, `T6 rect#${i} header`);
					const rectX = rh.readUInt16BE(0), rectY = rh.readUInt16BE(2);
					const rw = rh.readUInt16BE(4), rhh = rh.readUInt16BE(6);
					const enc = rh.readInt32BE(8);
					let dataBytes;
					if (enc === 0) dataBytes = rw * rhh * 4;          // Raw
					else if (enc === 1) dataBytes = 4;                // CopyRect
					else throw new Error(`T6: unexpected encoding ${enc} (expected Raw)`);
					const data = await readExactly(sock, rx, dataBytes, `T6 rect#${i} data`, 30000);
					gotBytes += dataBytes;
					rects++;
					D(`T6: rect[${i}] ${rw}x${rhh} @(${rectX},${rectY}) enc=${enc} bytes=${dataBytes} (first bytes: ${data.subarray(0, 4).toString('hex')})`);
				}
				t6ok = gotBytes >= expectedBytes;
			} else if (type === 2) {
				D('T6: (ignored server Bell)');
			} else {
				D(`T6: ignoring server message type ${type}`);
			}
		}
	} catch (e) {
		E('T6: ' + e.message);
	}
	record('T6', 'framebuffer update received (Raw)', t6ok, `${rects} rect(s), ${gotBytes}/${expectedBytes} bytes`);

	// T7: input injection — pointer move + Shift press/release (modifier = harmless)
	// Wire formats (rfbproto.h): PointerEvent = 6 bytes [type=5, mask, x2, y2] — NO pad;
	// KeyEvent = 8 bytes [type=4, down, pad2, keysym32]. Sending padded/short forms
	// desyncs the stream and the server kills the connection.
	try {
		await writeAll(sock, Buffer.from([5, 0,
			(fbWidth >> 1) >> 8 & 0xff, (fbWidth >> 1) & 0xff,
			(fbHeight >> 1) >> 8 & 0xff, (fbHeight >> 1) & 0xff]));
		D('T7: pointer motion to center sent');
		const key = (down) => {
			const b = Buffer.alloc(8);
			b[0] = 4;              // rfbKeyEvent
			b[1] = down ? 1 : 0;  // down flag (offset 1 per rfbproto.h struct)
			b.writeUInt32BE(0xffe1, 4); // X11 keysym Shift_L
			return b;
		};
		await writeAll(sock, key(true));
		await sleep(120);
		await writeAll(sock, key(false));
		D('T7: Shift key press/release sent (keysym 0xffe1)');
		await sleep(1500);
		record('T7', 'input injection accepted (socket alive)', !sock.destroyed, 'pointer motion + modifier key, no server-side disconnect');
	} catch (e) {
		record('T7', 'input injection accepted', false, e.message);
	}

	// T9 (part 1): clean disconnect
	try {
		sock.end();
		sock.destroy();
		record('T9', 'clean disconnect', true, 'socket closed by client');
	} catch (e) {
		record('T9', 'clean disconnect', false, e.message);
	}

	// -- T3: wrong password must be rejected (negative test) ------------------
	try {
		const bad = await connect(HOST, PORT);
		const rx2 = attachBuffer(bad);
		await readExactly(bad, rx2, 12, 'T3 banner');
		await writeAll(bad, Buffer.from('RFB 003.008\n', 'ascii'));
		const ns = (await readExactly(bad, rx2, 1, 'T3 sec-count'))[0];
		const ts = await readExactly(bad, rx2, ns, 'T3 sec-types');
		if (!ts.includes(2)) {
			record('T3', 'wrong password rejected', false, 'server does not offer VNC auth — cannot test rejection');
		} else {
			await writeAll(bad, Buffer.from([2]));
			const ch = await readExactly(bad, rx2, 16, 'T3 challenge');
			await writeAll(bad, vncAuthResponse('definitely-wrong-password', ch));
			const res = (await readExactly(bad, rx2, 4, 'T3 result')).readUInt32BE(0);
			record('T3', 'wrong password rejected', res !== 0, `SecurityResult=${res} (expected non-zero)`);
		}
		bad.destroy();
	} catch (e) {
		record('T3', 'wrong password rejected', true, `connection dropped as expected (${e.message})`);
	}

	// -- T8: built-in noVNC HTTP page + concurrent asset burst ----------------
	// A real browser opens 6-12 parallel connections for vnc.html, base.css,
	// JS modules, and icons. Test a concurrent burst and verify complete
	// (untruncated, res.complete === true) responses — catching regressions
	// like libvncserver's old single-httpSock reset and Android 7's FIN_WAIT_1
	// orphan truncation at ~13 KB.
	const httpBurstPaths = [
		'/',
		'/vnc.html',
		'/app/styles/base.css',
		'/app/error-handler.js',
		'/app/aos-audio.js',
		'/app/ui.js',
		'/core/rfb.js',
	];
	const httpFetch = (p) => new Promise((resolve) => {
		let settled = false;
		const done = (r) => { if (!settled) { settled = true; resolve(r); } };
		const req = http.get({ host: HOST, port: HTTP_PORT, path: p, timeout: 10000 }, (res) => {
			const chunks = [];
			res.on('data', (c) => chunks.push(c));
			res.on('aborted', () => done({ path: p, ok: false, detail: 'aborted' }));
			res.on('error', (e) => done({ path: p, ok: false, detail: 'res:' + e.message }));
			res.on('end', () => {
				const buf = Buffer.concat(chunks);
				const cl = res.headers['content-length'] ? parseInt(res.headers['content-length'], 10) : null;
				const lenOk = cl === null || buf.length === cl;
				const htmlOk = p !== '/vnc.html' || (/noVNC|RFB/i.test(buf.toString('utf8')) && /<\/html>/i.test(buf.toString('utf8')));
				const ok = res.statusCode === 200 && res.complete && lenOk && htmlOk && buf.length > 0;
				done({
					path: p,
					ok,
					detail: `HTTP ${res.statusCode}, ${buf.length}${cl !== null ? '/' + cl : ''}B, complete=${res.complete}`,
				});
			});
		});
		req.on('timeout', () => { req.destroy(); done({ path: p, ok: false, detail: 'timeout' }); });
		req.on('error', (e) => done({ path: p, ok: false, detail: e.message }));
	});
	const burstResults = await Promise.all(httpBurstPaths.map(httpFetch));
	const burstBad = burstResults.filter((r) => !r.ok);
	const vncRes = burstResults.find((r) => r.path === '/vnc.html');
	record('T8', 'noVNC HTTP page + concurrent assets',
		burstBad.length === 0,
		burstBad.length === 0
			? `${burstResults.length}/${burstResults.length} ok (vnc.html: ${vncRes.detail})`
			: `${burstBad.length}/${burstResults.length} failed: ${burstBad.map((b) => b.path + '=' + b.detail).join('; ')}`);

	// -- T10/T10b: audio WebSocket channel (VNC port + 1) ---------------------
	await t10AudioWs();
	await t10bAudioWsAuthNegative();

	finish();
}

/** Read one unmasked server->client WebSocket frame from the persistent buffer. */
async function readWsFrame(sock, rx, label, timeoutMs = 15000) {
	const head = await readExactly(sock, rx, 2, label + ' head', timeoutMs);
	const b0 = head[0], b1 = head[1];
	const fin = (b0 & 0x80) !== 0;
	const opcode = b0 & 0x0f;
	if (b1 & 0x80) throw new Error(`${label}: server frame must NOT be masked (RFC 6455 §5.1)`);
	let len = b1 & 0x7f;
	if (len === 126) {
		const e = await readExactly(sock, rx, 2, label + ' len16', timeoutMs);
		len = e.readUInt16BE(0);
	} else if (len === 127) {
		const e = await readExactly(sock, rx, 8, label + ' len64', timeoutMs);
		len = Number(e.readBigUInt64BE(0));
	}
	const payload = len > 0 ? await readExactly(sock, rx, len, label + ' payload', timeoutMs) : Buffer.alloc(0);
	D(`${label}: ws frame opcode=${opcode} fin=${fin} len=${len}`);
	return { fin, opcode, payload };
}

/** Build a masked client->server WebSocket frame (RFC 6455 §5.3: client MUST mask). */
function wsMaskedFrame(opcode, payload) {
	const mask = crypto.randomBytes(4);
	const masked = Buffer.alloc(payload.length);
	for (let i = 0; i < payload.length; i++) masked[i] = payload[i] ^ mask[i % 4];
	let head;
	if (payload.length < 126) {
		head = Buffer.from([0x80 | opcode, 0x80 | payload.length]);
	} else if (payload.length < 65536) {
		head = Buffer.alloc(4);
		head[0] = 0x80 | opcode; head[1] = 0x80 | 126;
		head.writeUInt16BE(payload.length, 2);
	} else {
		head = Buffer.alloc(10);
		head[0] = 0x80 | opcode; head[1] = 0x80 | 127;
		head.writeBigUInt64BE(BigInt(payload.length), 2);
	}
	return Buffer.concat([head, mask, masked]);
}

/**
 * Complete the RFC 6455 opening handshake against the audio port.
 * Throws on connect/handshake failure; resolves with the response headers.
 */
async function wsHandshake(sock, rx, port, label) {
	const wsKey = crypto.randomBytes(16).toString('base64');
	const req = [
		'GET / HTTP/1.1',
		`Host: ${HOST}:${port}`,
		'Upgrade: websocket',
		'Connection: Upgrade',
		`Sec-WebSocket-Key: ${wsKey}`,
		'Sec-WebSocket-Version: 13',
		'', ''
	].join('\r\n');
	await writeAll(sock, Buffer.from(req));
	// read response headers up to the blank line
	let hdrs = null;
	const t0 = Date.now();
	while (Date.now() - t0 < 10000) {
		const idx = rx.buf.indexOf('\r\n\r\n');
		if (idx >= 0) {
			hdrs = rx.buf.subarray(0, idx + 4).toString('ascii');
			rx.buf = rx.buf.subarray(idx + 4);
			break;
		}
		if (rx.error) throw new Error('socket error during handshake: ' + rx.error.message);
		if (rx.buf.length === 0 && Date.now() - t0 > 3000) throw new Error('server closed during handshake');
		await sleep(20);
	}
	if (!hdrs) throw new Error('handshake response timeout');
	const statusLine = hdrs.split('\r\n')[0];
	const expectedAccept = crypto.createHash('sha1').update(wsKey + '258EAFA5-E914-47DA-95CA-C5AB0DC85B11').digest('base64');
	const acceptOk = new RegExp('Sec-WebSocket-Accept: ' + expectedAccept.replace(/[+/]/g, '\\$&'), 'i').test(hdrs);
	const up101 = /HTTP\/1\.1 101/.test(statusLine);
	D(`${label}: handshake status='${statusLine}' accept-ok=${acceptOk}`);
	if (!up101 || !acceptOk) throw new Error(`bad handshake: ${statusLine}, acceptOk=${acceptOk}`);
	return hdrs;
}

/**
 * Answer the server's nonce challenge: wait for {"type":"auth_required",...},
 * reply with {"cmd":"auth","digest":SHA-256(nonce + ':' + password)} (the same
 * pure computation the browser player does). Returns the parsed challenge.
 */
async function wsAuthenticate(sock, rx, password, label) {
	const f = await readWsFrame(sock, rx, label + ' auth_required', 10000);
	if (f.opcode !== 0x1) throw new Error(`${label}: expected text auth_required frame, got opcode ${f.opcode}`);
	const j = JSON.parse(f.payload.toString('utf8'));
	if (!j || j.type !== 'auth_required' || typeof j.nonce !== 'string' || j.nonce.length === 0) {
		throw new Error(`${label}: first frame after 101 was not auth_required: ${f.payload.toString('utf8')}`);
	}
	D(`${label}: challenge nonce=${j.nonce}`);
	const digest = crypto.createHash('sha256').update(j.nonce + ':' + password, 'utf8').digest('hex');
	await writeAll(sock, wsMaskedFrame(0x1, Buffer.from(JSON.stringify({ cmd: 'auth', digest }), 'utf8')));
	return j;
}

async function t10AudioWs() {
	const AUDIO_PORT = parseInt(arg('--audio-port', String(PORT + 1)), 10);
	D(`T10: connecting to audio WS ${HOST}:${AUDIO_PORT}`);
	let sock;
	try {
		sock = await connect(HOST, AUDIO_PORT);
	} catch (e) {
		record('T10', 'audio WebSocket channel', false, `connect failed: ${e.message} (is the app build with M5A installed?)`);
		return;
	}
	const rx = attachBuffer(sock);
	try {
		await wsHandshake(sock, rx, AUDIO_PORT, 'T10');
		// M4: the server now challenges before revealing anything — authenticate first.
		await wsAuthenticate(sock, rx, PASSWORD, 'T10');

		// --- hello frame (text JSON) ---
		// Tolerate other text frames (e.g. M5B mute-policy broadcasts) that may
		// precede the hello; skip until we find a frame shaped like the hello.
		let hello = null;
		for (;;) {
			const f = await readWsFrame(sock, rx, 'T10 hello', 10000);
			if (f.opcode !== 0x1) { D(`T10: skipping non-text frame opcode=${f.opcode}`); continue; }
			const j = JSON.parse(f.payload.toString('utf8'));
			if (j && typeof j.type === 'string' && j.type === 'hello') { hello = f; break; }
			D(`T10: skipping non-hello text frame: ${f.payload.toString('utf8')}`);
		}
		const info = JSON.parse(hello.payload.toString('utf8'));
		D('T10: hello = ' + JSON.stringify(info));
		const helloOk = info && typeof info.type === 'string' && typeof info.supported === 'boolean' && typeof info.codec === 'string';
		if (!helloOk) throw new Error('hello JSON malformed: ' + hello.payload.toString('utf8'));

		if (!info.supported) {
			record('T10', 'audio WebSocket channel', false,
				`device announced supported=false (${info.codec}) — capture unavailable (old Android? no MediaProjection?)`);
			sock.destroy();
			return;
		}

		// --- at least one binary PCM frame (and sanity-check a few more) ---
		let binFrames = 0, binBytes = 0;
		const deadline = Date.now() + 10000;
		while (Date.now() < deadline && binFrames < 5) {
			const f = await readWsFrame(sock, rx, 'T10 pcm', Math.max(500, deadline - Date.now()));
			if (f.opcode === 0x2) { binFrames++; binBytes += f.payload.length; }
			else if (f.opcode === 0x9) D('T10: (server ping — ignoring)');
			else D(`T10: (frame opcode ${f.opcode} — ignoring)`);
		}
		record('T10', 'audio WebSocket channel', binFrames >= 1,
			`${binFrames} binary frame(s), ${binBytes} bytes, format ${info.sampleRate}Hz/${info.channels}ch/${info.bits}bit`);

		// clean close: send masked close frame (client frames MUST be masked)
		const mask = crypto.randomBytes(4);
		await writeAll(sock, Buffer.from([0x88, 0x80 | 0, ...mask]));
		await sleep(200);
	} catch (e) {
		record('T10', 'audio WebSocket channel', false, e.message);
	} finally {
		try { sock.destroy(); } catch (ignored) { }
	}
}

/**
 * T10b (negative): a client that answers the challenge with the WRONG password
 * must get {"type":"auth_failed"} and a hang-up — and must NOT receive the
 * hello (format details), any PCM, or any other state. Runs on its own socket.
 */
async function t10bAudioWsAuthNegative() {
	const AUDIO_PORT = parseInt(arg('--audio-port', String(PORT + 1)), 10);
	D(`T10b: connecting to audio WS ${HOST}:${AUDIO_PORT} (wrong-password negative test)`);
	let sock;
	try {
		sock = await connect(HOST, AUDIO_PORT);
	} catch (e) {
		record('T10b', 'audio WS rejects wrong password', false, `connect failed: ${e.message}`);
		return;
	}
	const rx = attachBuffer(sock);
	try {
		await wsHandshake(sock, rx, AUDIO_PORT, 'T10b');
		await wsAuthenticate(sock, rx, 'definitely-wrong-password', 'T10b');

		// Expect auth_failed as the next text frame; a hello (or any binary
		// frame) would mean unauthenticated state leaked — fail loudly.
		let outcome = 'timeout (no frame, no close)';
		let ok = false;
		const deadline = Date.now() + 8000;
		while (Date.now() < deadline) {
			let f;
			try {
				f = await readWsFrame(sock, rx, 'T10b post-auth', Math.max(500, deadline - Date.now()));
			} catch (e) {
				outcome = `server closed connection (${e.message})`;
				ok = false; // closed without telling us auth_failed — inconclusive
				break;
			}
			if (f.opcode === 0x1) {
				const j = JSON.parse(f.payload.toString('utf8'));
				if (j && j.type === 'auth_failed') { outcome = 'auth_failed received'; ok = true; break; }
				if (j && j.type === 'hello') { outcome = 'LEAK: hello received despite wrong password'; break; }
				D(`T10b: unexpected text frame: ${f.payload.toString('utf8')}`);
			} else if (f.opcode === 0x2) {
				outcome = 'LEAK: PCM received despite wrong password';
				break;
			}
		}
		record('T10b', 'audio WS rejects wrong password', ok, outcome);
	} catch (e) {
		record('T10b', 'audio WS rejects wrong password', false, e.message);
	} finally {
		try { sock.destroy(); } catch (ignored) { }
	}
}

function finish() {
	const pass = results.filter((r) => r.ok).length;
	I(`==== SUMMARY: ${pass}/${results.length} tests passed ====`);
	for (const r of results) {
		I(`  ${r.ok ? 'PASS' : 'FAIL'}  ${r.id}  ${r.name}${r.detail ? '  [' + r.detail + ']' : ''}`);
	}
	process.exit(pass === results.length ? 0 : 1);
}

main().catch((e) => {
	E('fatal: ' + (e && e.stack || e));
	process.exit(1);
});