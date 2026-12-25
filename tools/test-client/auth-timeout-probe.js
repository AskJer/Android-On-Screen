#!/usr/bin/env node
// ---------------------------------------------------------------------------
// auth-timeout-probe.js — measures how long the AOS VNC server keeps a client
// connection open while the client goes SILENT during the authentication
// handshake. This mimics a real browser user (noVNC) taking a long time to
// read the password dialog and type credentials.
//
// Bug being verified: droidvnc-ng.c set rfbMaxClientWait = 5000, so the server
// dropped any connection ("ReadExact: select timeout") after 5 s of read
// silence. Fix raises it to 30000 ms (upstream libvncserver default 20000).
//
// IMPORTANT — transport matters:
//   * Raw TCP clients use blocking recv(); the select-timeout path in
//     rfbReadExactTimeout is never reached, so raw TCP never drops.
//   * noVNC connects over WEBSOCKET on the RFB port; webSocketsDecode()
//     returns EAGAIN when no frame is buffered, so rfbReadExactTimeout's
//     select() with rfbMaxClientWait applies and the server drops after 5 s.
//   => Default transport is 'ws' (the real browser path). 'tcp' is kept as a
//      control (expect: no drop even pre-fix).
//
// Phases (each opens a fresh connection):
//   A: banner exchange -> read security types -> go silent.
//      Server is blocked reading the 1-byte security-type selection.
//   B: banner exchange -> echo -> select VNC auth (byte 0x02) -> read 16-byte
//      challenge -> go silent. Server is blocked reading the auth response.
//
// Measures: seconds from last client activity to server closing the connection.
// Expected (ws): ~5 s before the fix, ~30 s after.
//
// Usage:
//   node auth-timeout-probe.js [--host 192.168.0.164] [--port 5900]
//                                 [--transport ws|tcp] [--sectype 2|16]
// Host default resolved via tools/device.sh ip (serial-aware).
//
// NOTE on --sectype: the server offers 2 (plain VNC auth) and 16 (Tight
// channel). Only the TIGHT path (16) reads the auth response SYNCHRONOUSLY
// in the security handler (rfbAuthProcessClientMessage), so only that path
// exhibits the rfbMaxClientWait drop while the client is silent. The real
// noVNC browser flow lands on the tight path (see logcat 12-24 18:17).
// Default here is 16 to faithfully reproduce the browser experience.
// ---------------------------------------------------------------------------
'use strict';
const net = require('net');
const crypto = require('crypto');
const { execFileSync } = require('child_process');
const path = require('path');

const args = process.argv.slice(2);
function argVal(name, dflt) {
	const i = args.indexOf('--' + name);
	return i >= 0 && args[i + 1] ? args[i + 1] : dflt;
}

const PORT = parseInt(argVal('port', '5900'), 10);
const TRANSPORT = argVal('transport', 'ws'); // 'ws' (default) or 'tcp'
const SEC_TYPE = parseInt(argVal('sectype', '16'), 10); // 16 = Tight channel (browser path), 2 = plain VNC auth
if (!['ws', 'tcp'].includes(TRANSPORT)) { console.error('bad --transport'); process.exit(3); }
let HOST = argVal('host', null);
if (!HOST) {
	const sh = path.join(__dirname, '..', 'device.sh');
	HOST = execFileSync('bash', [sh, 'ip'], { encoding: 'utf8' }).trim();
	console.log(`[probe] resolved host ${HOST} via tools/device.sh ip`);
}

const CAP_S = 90; // hard cap so a never-dropping server doesn't hang the probe

const now = () => Date.now();
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const log = (m) => console.log(`[probe ${new Date().toISOString()}] ${m}`);

function attachBuffer(sock) {
	const state = { buf: Buffer.alloc(0), error: null, closed: null };
	sock.on('data', (c) => { state.buf = Buffer.concat([state.buf, c]); });
	sock.on('error', (e) => { state.error = e; });
	sock.on('close', () => { if (!state.closed) state.closed = now(); });
	return state;
}

function readExactly(sock, state, n, label, timeoutMs = 20000) {
	return new Promise((resolve, reject) => {
		const start = now();
		const timer = setInterval(() => {
			if (state.closed || state.error) {
				clearInterval(timer);
				reject(new Error(`${label}: connection closed early (${state.error ? state.error.message : 'end'})`));
			} else if (state.buf.length >= n) {
				clearInterval(timer);
				const out = state.buf.subarray(0, n);
				state.buf = state.buf.subarray(n);
				resolve(out);
			} else if (now() - start > timeoutMs) {
				clearInterval(timer);
				reject(new Error(`${label}: timeout after ${state.buf.length}/${n} bytes`));
			}
		}, 2);
	});
}

function writeAll(sock, buf) {
	return new Promise((resolve, reject) => {
		sock.write(buf, (err) => err ? reject(new Error('write failed: ' + err.message)) : resolve());
	});
}

async function connect() {
	const sock = net.connect({ host: HOST, port: PORT });
	sock.setNoDelay(true);
	await new Promise((resolve, reject) => {
		sock.once('connect', resolve);
		sock.once('error', (e) => reject(new Error(`TCP connect ${HOST}:${PORT} failed: ${e.message}`)));
	});
	return sock;
}

// ---------------------------------------------------------------------------
// transport layer: raw bytes in/out, hiding TCP vs WebSocket framing
// ---------------------------------------------------------------------------
function makeTransport() {
	if (TRANSPORT === 'tcp') {
		return {
			name: 'tcp',
			async upg(sock, rx) { /* nothing */ },
			async readN(rx, n, label) { return readExactly(null, rx, n, label); },
			async write(sock, data) { await writeAll(sock, data); },
		};
	}
	// --- WebSocket transport (RFC 6455, same as noVNC -> libvncserver ws) ---
	return {
		name: 'ws',
		async upg(sock, rx) {
			const wsKey = crypto.randomBytes(16).toString('base64');
			const req = [
				`GET / HTTP/1.1`,
				`Host: ${HOST}:${PORT}`,
				`Origin: http://${HOST}:5800`,
				'Upgrade: websocket',
				'Connection: Upgrade',
				`Sec-WebSocket-Key: ${wsKey}`,
				'Sec-WebSocket-Version: 13',
				'Sec-WebSocket-Protocol: binary',
				'', ''
			].join('\r\n');
			await writeAll(sock, Buffer.from(req));
			const t0 = now();
			let hdrs = null;
			while (now() - t0 < 10000) {
				const i = rx.buf.indexOf('\r\n\r\n');
				if (i >= 0) {
					hdrs = rx.buf.subarray(0, i).toString('ascii');
					rx.buf = rx.buf.subarray(i + 4);
					break;
				}
				if (rx.closed || rx.error) throw new Error('server closed during WS handshake');
				await sleep(20);
			}
			if (!hdrs) throw new Error('WS handshake response timeout');
			const statusLine = hdrs.split('\r\n')[0];
			if (!/HTTP\/1\.1 101/.test(statusLine)) throw new Error(`WS handshake failed: ${statusLine}`);
			log(`WS handshake: ${statusLine} — RFB now runs over WebSocket frames`);
		},
		async readN(rx, n, label) {
			// Read exactly n payload bytes across WS frames, skipping pings/pongs.
			// Leftover bytes from a larger frame are kept for the next readN call.
			if (!rx._wsLeft) rx._wsLeft = Buffer.alloc(0);
			while (rx._wsLeft.length < n) {
				const f = await readWsFrame(rx, label);
				if (f.opcode === 0x8) { // close
					if (!rx.closed) rx.closed = now();
					throw new Error(`${label}: server sent WS close frame`);
				}
				if (f.opcode === 0x9 || f.opcode === 0xA) { log(`(ws ${f.opcode === 0x9 ? 'ping' : 'pong'} — ignored)`); continue; }
				rx._wsLeft = Buffer.concat([rx._wsLeft, f.payload]);
			}
			const out = rx._wsLeft.subarray(0, n);
			rx._wsLeft = rx._wsLeft.subarray(n);
			return out;
		},
		async write(sock, data) {
			// Client->server frames MUST be masked (RFC 6455 §5.3).
			const mask = crypto.randomBytes(4);
			const masked = Buffer.from(data);
			for (let i = 0; i < masked.length; i++) masked[i] ^= mask[i & 3];
			const len = masked.length;
			let head;
			if (len < 126) head = Buffer.from([0x82, 0x80 | len]);
			else if (len < 65536) { head = Buffer.alloc(4); head[0] = 0x82; head[1] = 0x80 | 126; head.writeUInt16BE(len, 2); }
			else { head = Buffer.alloc(10); head[0] = 0x82; head[1] = 0x80 | 127; head.writeBigUInt64BE(BigInt(len), 2); }
			await writeAll(sock, Buffer.concat([head, mask, masked]));
		},
	};
}

/** Read one unmasked server->client WS frame (header + payload) from rx buffer. */
async function readWsFrame(rx, label) {
	const head = await readExactly(null, rx, 2, label + ' ws-head');
	const b0 = head[0], b1 = head[1];
	const opcode = b0 & 0x0f;
	if (b1 & 0x80) throw new Error(`${label}: server frame must NOT be masked`);
	let len = b1 & 0x7f;
	if (len === 126) len = (await readExactly(null, rx, 2, label + ' ws-len16')).readUInt16BE(0);
	else if (len === 127) len = Number((await readExactly(null, rx, 8, label + ' ws-len64')).readBigUInt64BE(0));
	const payload = len > 0 ? await readExactly(null, rx, len, label + ' ws-payload') : Buffer.alloc(0);
	return { opcode, payload };
}

/**
 * One silent-wait phase. Returns seconds until server closed the connection
 * (measured from `lastActivity`), or null if the connection survived the cap.
 */
async function phase(name, tp, fn) {
	log(`PHASE ${name}: connecting to ${HOST}:${PORT} over ${tp.name}`);
	const sock = await connect();
	const rx = attachBuffer(sock);
	try {
		await tp.upg(sock, rx);
		await fn(sock, rx, tp);
		// Client is now silent. Wait for server close or the cap.
		const lastActivity = now();
		while (!rx.closed && !rx.error && now() - lastActivity < CAP_S * 1000) {
			await sleep(100);
		}
		if (rx.closed) {
			const secs = (rx.closed - lastActivity) / 1000;
			log(`PHASE ${name}: server closed connection after ${secs.toFixed(1)} s of client silence`);
			return secs;
		}
		log(`PHASE ${name}: connection still alive after ${CAP_S} s (no drop — timeout raised past cap)`);
		return null;
	} catch (e) {
		log(`PHASE ${name}: ${e.message}`);
		throw e;
	} finally {
		sock.destroy();
	}
}

/** Shared handshake: banner read + echo + security-type list read. */
async function bannerAndTypes(sock, rx, tp) {
	const banner = (await tp.readN(rx, 12, 'banner')).toString('ascii');
	if (!/^RFB 00[23]\.\d{3}\n$/.test(banner)) throw new Error(`bad banner: ${JSON.stringify(banner)}`);
	log(`banner: ${JSON.stringify(banner)} — echoing back`);
	await tp.write(sock, Buffer.from(banner, 'ascii'));
	const nsec = (await tp.readN(rx, 1, 'sec-count'))[0];
	const types = nsec ? (await tp.readN(rx, nsec, 'sec-types')).toString('hex') : '(none)';
	log(`server offered ${nsec} security type(s): ${types}`);
	if (!nsec) throw new Error('server offered no security types');
	return banner;
}

async function main() {
	log(`target ${HOST}:${PORT}; transport=${TRANSPORT}; cap ${CAP_S}s; pre-fix expectation (ws) ~5s, post-fix ~30s`);

	const tp = makeTransport();

	// Phase A: silent while server awaits the security-type selection byte.
	const a = await phase('A: wait security-type selection', tp, async (sock, rx) => {
		await bannerAndTypes(sock, rx, tp);
		log('PHASE A: going silent (like noVNC user reading the password dialog)');
	});

	// Phase B: silent while server awaits the VNC-auth response after challenge.
	const b = await phase(`B: wait VNC auth response (sectype ${SEC_TYPE})`, tp, async (sock, rx, t) => {
		await bannerAndTypes(sock, rx, t);
		await t.write(sock, Buffer.from([SEC_TYPE])); // 16 = Tight channel, 2 = plain VNC auth
		if (tp.name === 'tcp') {
			// Raw TCP control path: just read the 16-byte challenge plainly.
			const challenge = await t.readN(rx, 16, 'auth challenge');
			log(`got 16-byte challenge: ${challenge.toString('hex')}`);
			log('PHASE B: going silent (like a user typing slowly before pressing Send Credentials)');
			return;
		}
		// Drain the server's reply burst (tight channel emits tunnel caps, auth
		// caps, then the 16-byte VNC auth challenge) until the stream goes idle.
		// The exact bytes don't matter for the silence measurement — what matters
		// is that the server has finished sending and is now blocked reading our
		// (nonexistent) auth response.
		let bytes = 0;
		let lastByteAt = now();
		const burstStart = now();
		while (now() - burstStart < 8000) {
			let f;
			try {
				// short-timeout frame read: use a race so we can detect idle
				f = await Promise.race([
					readWsFrame(rx, 'phaseB drain'),
					sleep(700).then(() => null),
				]);
			} catch (e) { break; } // closed early — fine, that's the measurement
			if (f === null) break; // 700 ms idle => burst done
			if (f.opcode === 0x9) { log('(ws ping — ignored)'); continue; }
			bytes += f.payload.length;
			lastByteAt = now();
			if (now() - lastByteAt > 700) break;
		}
		log(`drained ${bytes} byte(s) of server reply burst`);
		log('PHASE B: going silent (like a user typing slowly before pressing Send Credentials)');
	});

	// Verdict.
	const vals = [a, b].filter((v) => v !== null);
	if (!vals.length) {
		log('VERDICT: PASS — server kept both connections open past the cap (timeout >= ' + CAP_S + 's)');
		process.exit(0);
	}
	const maxSeen = Math.max(...vals);
	if (maxSeen >= 25) {
		log(`VERDICT: PASS — silence tolerance ~${maxSeen.toFixed(1)} s (>= 25 s; fix is in effect)`);
		process.exit(0);
	} else if (maxSeen <= 8) {
		log(`VERDICT: FAIL — server dropped after ~${maxSeen.toFixed(1)} s (5 s timeout still active; fix NOT in effect)`);
		process.exit(1);
	} else {
		log(`VERDICT: UNCLEAR — tolerance ~${maxSeen.toFixed(1)} s; expected ~30 s. Check logcat for 'ReadExact: select timeout'.`);
		process.exit(2);
	}
}

main().catch((e) => { log(`FATAL: ${e.message}`); process.exit(3); });