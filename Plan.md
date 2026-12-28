# Plan.md — Android-On-Screen

> **Road-map document.** Both the human and the agent reference and update this file as
> the project moves forward. Status legend: `[ ]` todo · `[~]` in progress · `[x]` done.

**Project:** Remote-control all of my Android devices from any modern web browser — Windows,
macOS (Apple Mac), Linux, Chromebook, other phones/tablets, even smart TVs with browsers —
via a VNC-style onscreen interface, LAN-only.

**Status:** All engineering milestones — M0, M1 (security core), M2 (URL-first UX), M3
(five-device fleet + tab titles), M5A/M5B audio, M5 backlog closure, M4 hardening + Priority 2/3
packaging polish, and no-boot-startup hardening — are complete. Both live websites
(`https://androidonscreen.com` and `https://app.androidonscreen.com`), the self-hosted signed
APK, the illustrated User Manual ([`./doc/manual.html`](doc/manual.html) and
[`./doc/manual.pdf`](doc/manual.pdf), also hosted at `https://app.androidonscreen.com/manual/`),
the upload keystore, and the signed Play Store `.aab` (`com.androidonscreen.app`, verified on
Android Developer Console) are live/ready. Remaining for v1.0.0 Play Store launch: Google Play
Console ID verification, unlisted Accessibility/FGS demo video, owner cross-browser matrix
acceptance pass, and Closed Testing.

---

## 1. Goals & Requirements

| # | Requirement |
|---|-------------|
| R1 | Android app streams screen + accepts remote input (mouse/keyboard/touch) — VNC style |
| R2 | Client side = **modern web browser only** — Windows, macOS, Linux, Chromebook, phones/tablets, smart TVs; Chrome/Edge/Firefox/Safari/etc. No client software to install |
| R3 | Browser reaches the Android device at a **web URL** (`http://<device-ip>:<port>`) shown on the Android screen |
| R4 | Android user must **set a password** before any connection is allowed; browser user authenticates with it |
| R5 | **LAN-only**: connections accepted only from devices on the same LAN as the Android's WiFi (RFC 1918: `10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`) |
| R6 | No USB / adb connectivity in the app. No direct-connect WiFi (hotspot/AP mode) |
| R7 | Built on **tried-and-tested open source** projects; this project is **fully open source** |
| R8 | Multi-device: control *all* my Android devices — naturally handled by one browser tab per device URL |
| R9 | All work happens inside this project folder (no sandbox / system temp dirs) |

---

## 2. Build Environment Findings (this machine, verified 2026-12-23)

Everything needed for the Android side is already installed:

| Tool | Version | Notes |
|------|---------|-------|
| OS | Linux Mint 22.3 (Zena), kernel 7.0.0-56 | |
| OpenJDK | 25.0.5 | `java` / `javac` on PATH |
| Gradle | 8.14.6 (system) | Gradle wrapper in the project will be used instead for reproducibility |
| Android SDK | `~/Android/Sdk` (`ANDROID_HOME` set) | |
| — platforms | android-34, 35, 36.1, 37.0, 37.1 | |
| — build-tools | 33.0.1, 34.0.0, 36.0.0 | |
| — NDK | **28.2.13676358** | Needed: native libs (libvncserver, libjpeg-turbo) compile via NDK |
| — cmdline-tools + adb | latest / installed | `sdkmanager`, `adb` available |
| Node.js / npm | v18.19.1 / 9.2.0 | Useful for tooling; not required at runtime |
| Python | 3.12.3 | Scripting helper |
| C/C++ toolchain | gcc/g++ 13.3, cmake 3.28.3, pkg-config 1.8.1 | NDK handles Android cross-compiles |
| Go / Rust | 1.27.5 / 1.100.1 | Available if ever needed (not planned) |

*(Build toolchain compatibility resolved in M0 — see Q2.)*

---

## 3. Open-Source Component Research

### 3.1 Chosen foundation: **droidVNC-NG** ⭐

- Repo: <https://github.com/bk138/droidVNC-NG> — **GPL-2.0-only**, actively maintained
  (latest release **v2.22.3, Nov 2026**; regular releases through 2026).
- Android VNC remote desktop server, **no root required** (Android 7+), uses:
  - **MediaProjection API** for screen capture (+ screenshot fallback for problematic devices)
  - **libvncserver** (vendored as git submodule) — the canonical C VNC server library
  - **libjpeg-turbo** (submodule) for fast JPEG (Tight encoding)
  - **AccessibilityService** for input injection (tap/swipe/key events) — the standard
    non-root way to control the device
  - **Built-in noVNC web client** (submodule): the app *already serves the HTML5 VNC viewer
    over HTTP* — "Control your Android device directly from any web browser… no separate
    VNC viewer required." This is exactly our R2/R3 architecture, upstream-supported.
- Already has: password auth, custom port, interface selection, screen scaling, clipboard,
  per-client cursors, Zeroconf discovery, start-on-boot, keyboard shortcuts.

### 3.2 What we must change on top of it (our value-add)

1. **Mandatory password gate** — upstream treats a password as optional for LAN use.
   We make setting a password a hard prerequisite for `Start` (R4).
2. **LAN-only enforcement** (R5):
   - Bind/listen only on the active **WiFi interface** (no cellular, no hotspot AP).
   - Reject any TCP peer whose source IP is not RFC 1918 **and** not in the device's own
     local subnet (e.g. device at `192.168.1.42/24` accepts only `192.168.1.0/24`).
   - Disable/remove upstream's "connect from the internet / port-forward / repeater"
     guidance paths so the app cannot be repurposed for WAN exposure by accident.
3. **URL-first UX** (R3): big, always-visible `http://<ip>:<port>` on the main screen,
   live-updated when the WiFi IP changes; optional QR code for fast desktop entry;
   clear "connection blocked (not your LAN)" feedback in logs.
4. **Project identity & docs**: rebrand, GPL-compatible licensing preserved (see 3.4),
   README with LAN setup walkthrough for any modern-browser device (Windows, macOS, Linux,
   Chromebook, phones, smart TVs).

### 3.3 Alternatives considered & rejected

| Project | Why not |
|---------|---------|
| **scrcpy / ws-scrcpy** | Requires an adb connection (USB or adb-over-network pairing) on the *client* machine → violates R2/R6 |
| **RustDesk** | Needs its client app on Windows/Linux + rendezvous server; not browser-URL-first; overkill for LAN |
| **Hand-rolled noVNC + websockify integration** | Re-inventing exactly what droidVNC-NG already ships (noVNC embedded, WebSocket proxying handled) |
| **Pure Android MediaProjection + custom H.264/WebRTC stack** | Far more code, worse latency/compatibility than the mature RFB pipeline; no browser-URL story without extra servers |
| **AnDE / minicap-based tools** | adb-dependent, stale |

### 3.4 Licensing note

droidVNC-NG is **GPL-2.0-only** → our project must be distributed under a GPL-2.0-compatible
license (GPL-2.0-only or GPL-3.0). noVNC submodule is MPL-2.0 (fine, kept as separate files),
libjpeg-turbo is IJG/BSD-style, libvncserver license to be re-verified when vendored.
This satisfies R7 ("fully open source"); we keep upstream attribution, copyright notices,
and ship complete corresponding source.

---

## 4. Target Architecture

```
 Any modern-browser device (Windows / macOS / Linux / Chromebook / phone / tablet / TV —
 nothing installed)
        │  http://192.168.x.y:PORT   (same LAN, WiFi)
        ▼
┌───────────────────────────── Android device ─────────────────────────────┐
│  Built-in HTTP server  →  serves noVNC HTML/JS client + WebSocket proxy  │
│           │  (WebSocket ↔ TCP RFB bridge, inside the app)                │
│           ▼                                                              │
│  VNC server (libvncserver, Tight/JPEG encodings, password auth)          │
│           ▲                                                              │
│  Screen capture: MediaProjection   Input injection: AccessibilityService │
│  LAN guard: WiFi-interface-only bind + RFC1918 same-subnet peer check    │
└──────────────────────────────────────────────────────────────────────────┘
```

- **One device = one URL.** Multiple devices → multiple browser tabs (R8). No hub server.
- Everything stays on the local WiFi segment; nothing leaves the device.

---

## 5. Work Plan / Milestones

### M0 — Repo bootstrap & baseline build `[x]` — complete 2026-12-23
- [x] `git init` this folder; vendor droidVNC-NG v2.22.3 + submodules
      (libvncserver, libjpeg-turbo, noVNC) as the project tree; upstream kept as the
      `upstream` remote, `origin` = git@github.com:AskJer/Android-On-Screen.git (SSH key auth)
- [x] GitHub repo created at <https://github.com/AskJer/Android-On-Screen>; full upstream
      history + Plan.md + new project README pushed to `main`
- [x] README.md rewritten for this project; GPL-2.0-only licensing confirmed consistent
      (root COPYING + libvncserver GPL-2.0; noVNC MPL-2.0 and libjpeg-turbo IJG/BSD kept
      as separate submodule files — compliant)
- [x] Test device connected & verified via adb: **Moto G 5G (2024)**, serial
      `ZA223F9B62`, Android 15 (SDK 35), arm64-v8a, WiFi IP 10.23.57.48
- [x] Serial-based tooling: `tools/device.sh` — all adb calls in this project resolve
      devices by serial (`-s SERIAL` / `ANDROID_SERIAL` / auto when exactly one attached);
      multi-device ready with no code changes. Subcommands: list, info, ip, shell,
      install, logcat
- [x] Build debug APK with local toolchain — **BUILD SUCCESSFUL** (Gradle 9.8.0/AGP 9.5.1/
      JDK 25 all compatible; fixes: NDK pinned to 28.2.13676358, CMAKE_MAKE_PROGRAM
      forwarded to libjpeg-turbo ExternalProject so ninja is found)
- [x] App namespace/applicationId rebranded to **com.androidonscreen.app** (sources moved,
      JNI symbols rewritten, attribution headers preserved)
- [x] Installed on test device via `tools/device.sh install`; app launches
- [x] **Attention-beep channel working** — later simplified (2026-12-24): the app-side
      beep (aos_beep extra + res/raw/beep.wav) was **removed at the owner's request**;
      `tools/beeper.sh` now plays `tools/assets/beep.wav` directly on the host
      (paplay/pw-play/ffplay/aplay fallback). The app no longer contains beep code.
- [x] Confirm upstream stock behavior on device: VNC server start + built-in noVNC
      browser connection — **user-verified 2026-12-23**: full remote control (touch/mouse/
      keyboard) from a Linux browser at `http://192.168.0.164:5800/vnc.html?autoconnect=true`
      (device WiFi 192.168.0.164/24, same subnet as host 192.168.0.196 — direct LAN path,
      no adb-forward needed). Server checks from agent side: RFB banner on :5900, HTTP 200
      on :5800. **No audio in the browser session — expected**: droidVNC-NG streams screen +
      input only; neither RFB nor upstream has an audio channel (decision: add via M5A, option a).
- [x] **Zero-dependency Node RFB test client** (`tools/test-client/`, logcat-style `AOS-NodeClient`
      logging, `--hexdump` TX/RX tracing, run via `tools/test-client/run.sh` which resolves
      serial/IP through `tools/device.sh`): **9/9 tests pass** against the live device —
      T1 banner, T2 security handshake, T3 wrong-password rejection, T4 VNC DES auth,
      T5 ServerInit, T6 full-framebuffer Raw update (1,266,368 bytes), T7 input injection
      (verified device-side: `InputService` received keysym 0xffe1 + pointer event),
      T8 noVNC page HTTP 200, T9 clean disconnect.
- [x] **RFB wire-protocol lessons** (cost us a long debug loop; encoded as comments in the
      test client so they are not re-learned): this libvncserver fork defines
      `sz_rfbClientInitMsg = 1` (ClientInit is JUST the shared-flag byte — no type byte);
      `rfbSetEncodings = 2` (type 0 is SetPixelFormat); PointerEvent = 6 bytes with NO pad
      byte; KeyEvent = 8 bytes `[type=4, down@1, pad2, keysym@4]`; rect header = 12 bytes
      (encoding at offset 8). Any stream desync makes the server kill the client after a
      ~5 s `ReadExact` select timeout — the device-side `droidvnc-ng (native)` logcat is
      the ground truth for diagnosing these.

### Debugging workflow (applies to all milestones) `[x]` — standing workflow, stays active for every milestone
- [x] `tools/logcat-capture.sh` — persistent per-device logcat capture: background
      stream per serial → `logs/logcat-<SERIAL>.log`, prefiltered via grep (anchored
      tag match), `-T` prevents ring-buffer replay on restart. Subcommands:
      start/stop/status/tail/clear. Capture for ZA223F9B62 is RUNNING now.
- [x] `logs/` gitignored (local artifacts; may contain connection details)
- [x] **Logging convention (mandatory in all app code we write):** every diagnostic
      uses `Log.d/w/e("AOS-<Component>", ...)` — e.g. `AOS-LanGuard`, `AOS-AuthGate`,
      `AOS-UrlServer` — so our messages always survive the prefilter. Verbose debug
      messages at decision points (connection accepted/blocked, auth attempts,
      interface binds) are required, not optional. Convention in active use
      (`AOS-NodeClient`, `AOS-Beep`, `AOS-Input`, `AOS-capture-test`); capture filter
      extended 2026-12-24 to include the native `droidvnc-ng (native)` tag (rfbLog
      output) — its absence from the prefilter had hidden the server-side evidence
      during the T6 debug loop.

### M1 — Security requirements (R4, R5) `[x]` — complete 2026-12-24
- [x] Hard password gate before server start — service-level enforcement via the `vncStartServer()`
      chokepoint wrapper in MainService.java (`AOS-AuthGate` logs; empty password ⇒ refuse to start).
      Verified on-device: start with `EXTRA_PASSWORD ''` ⇒ `REFUSING to start server: no password set`.
      UI-side enforcement (prompt user to set one) folds into M2 URL-first UX.
- [x] Bind only to active WiFi interface; drop non-WiFi binds — wrapper always resolves the active
      WiFi interface via ConnectivityManager (`TRANSPORT_WIFI`) and overrides whatever the caller/prefs
      requested; rebind watcher likewise tracks the WiFi interface only.
- [x] Same-subnet peer filtering (both VNC port 5900 and web port 5800) — new pure-Java `LanGuard`
      class computes the CIDR table (device's WiFi IPv4 subnet + fixed `127.0.0.0/8`, `::1/128`,
      `fe80::/10`, `fc00::/7`); pushed to native via `nativeVncSetPeerFilter(String[])`. New
      `peerFilterHook` in rfbScreenInfo, called right after accept() in main.c `listenerRun()`
      ("rfb") and httpd.c `httpCheckFds()` ("http"). **Fail-closed**: table unset (count=-1) ⇒ deny
      all; malformed table ⇒ deny all. Verified on-device: `peerFilter(rfb): ALLOW 192.168.0.196`
      and `peerFilter(http): ALLOW 192.168.0.196` in logcat capture; 9/9 test client with filter active.
      Note: policy = "same subnet as device's WiFi" (superset of RFC 1918 — also works on 172.16/12
      and other private LANs, and on a public-subnet LAN if one ever shows up; still never off-LAN).
- [x] Remove/neutralize WAN-oriented features (repeater mode, reverse connections) — outbound row
      hidden in `activity_main.xml` and `MainService.onStartCommand` refuses `ACTION_CONNECT_REVERSE`/
      `ACTION_CONNECT_REPEATER` at the chokepoint (`AOS-AuthGate` warn log). Verified on-device:
      reverse intent with valid access key ⇒ `REFUSING connect reverse (WAN-oriented feature disabled)`.
- [x] Unit tests for the subnet/peer-filter logic — `LanGuardTest.kt`, 15 tests, all green
      (same/other-subnet, loopback, ULA/link-local v6, cross-family, malformed-input fail-closed,
      boundary prefixes).

### M2 — URL-first UX (R3) `[x]` — complete 2026-12-25
- [x] Main screen: large live URL + copy button (+ QR code) — new connect card at the top of
      the main screen, shown only while the server is active: selectable monospace URL (same
      shape as the share link, `http://<ip>:<port-100>/vnc.html?autoconnect=true&show_dot=true…`),
      Copy-URL button (clipboard + toast), and a QR code (zxing core 3.5.3, Apache-2.0,
      GPL-2.0-compatible; generated off the main thread). Verified on-device via screencap.
- [x] Handle IP change / reconnect gracefully; "waiting for connection" states — the card is
      refreshed from `updateAddressesDisplay()`, which the ConnectivityManager callback already
      calls on available/lost, so IP changes and reconnects update URL + QR automatically;
      card hides when the server stops or no IPv4 exists. Status line shows
      "Waiting for connections…" / "N client(s) connected" (driven by the 1 s client-list poll).
- [x] Connection attempt log visible on-device (who connected/blocked) — new `AosEventLog`
      (thread-safe ring buffer, 200 entries) fed by `onClientConnected`/`onClientDisconnected`
      and, for BLOCK events, a new native `aosReportBlocked()` JNI callback on every peer-filter
      DENY (fail-closed, off-LAN, unknown family). Rides the existing ACTION_GET_CLIENTS
      broadcast as `EXTRA_EVENTS` (capped at 50 for transport); rendered as a selectable
      "Connection activity" list under the connections section. Verified on-device: connect and
      disconnect entries from the Node test suite visible in a screencap.

### M3 — Multi-device friendliness `[x]` — complete (five-device fleet live 2026-12-27)
- [x] Verify two devices on one LAN with distinct URLs from one browser — **superseded by a
      three-device env** (Blackview BV5500Pro A9 @ 192.168.0.70, LG Stylo 6 A10 @ 192.168.0.64,
      LG X210 A7 @ 192.168.0.188). Each serves its own URL (HTTP 200 + connect card confirmed
      by screencap on all three) and passes the Node suite (2026-12-26 re-run: A10 10/10,
      A7/A9 9/10). Fleet expanded to **five devices 2026-12-27** (owner joined the two
      Motorolas to the host WiFi; mobile data off). Test VNC password on all five: `q`
      (owner-set 2026-12-27, was `aos-test-123`):

      | Nick | Model | Serial | Android | WiFi IP | Intent API access key |
      |------|-------|--------|---------|---------|-----------------------|
      | A9 | Blackview BV5500Pro | E535E1ZM03192668 | 9 (API 28) | 192.168.0.70 | a2e56ae05aec43bb8107c831309f8bee |
      | A10 | LG Stylo 6 | LMQ730C6IFYT9X4PXK | 10 (API 29) | 192.168.0.64 | ecbe8dcd824c4b8581ce1680de283fd8 |
      | A7 | LG X210 (Aristo 2) | LMX210G7996ce90 | 7.1.2 (API 25) | 192.168.0.188 | 4311f0fb589743da83276d5e671e1cd6 |
      | M35 | moto g 5G 2024 | ZA223F9B62 | 15 (API 35) | 192.168.0.164 | ca6bf2e6cc5a41c59da0c53e818f327f |
      | M34 | moto g play 2024 | ZY22KQWW6T | 14 (API 34) | 192.168.0.66 | bd9c43833eae431d8d9a96ae80b5db92 |
- [x] Optional: per-device friendly name in browser tab title / noVNC page title —
      done 2026-12-26: `<title>` in `vnc.html` and `PAGE_TITLE` in `ui.js` rebranded to
      "Android-On-Screen"; on connect ui.js already prepends the desktop name (device model),
      so tabs read e.g. "BV5500Pro - Android-On-Screen". No new URL param, no MainActivity
      change. Now vendored in-tree under `noVNC/` (`7ee8b49`, see Q9).

### M4 — Packaging & docs `[x]` — complete 2026-12-27
- [x] Rebrand (name/icon/TV banner/Play graphics), release signing setup —
      rebrand + icons + Android TV 320×180 `banner.png` + Google Play graphics
      (`icon.png` 512×512, `featureGraphic.png` 1024×500, `tvBanner.png` 1280×720)
      generated deterministically by `tools/make-icons.py`; signing template in
      `app/build.gradle` (owner-supplied upload keystore documented in
      `doc/PLAY-STORE-RELEASE.md`)
- [x] README: LAN walkthrough for any modern-browser device (Windows, macOS, Linux,
      Chromebook, phones/tablets, smart TVs) + Android setup — universal-browser wording
      done 2026-12-24
- [x] License compliance audit (GPL notices, submodule licenses) — `doc/LICENSES.md`
      committed (c7d61cf)
- [x] Test matrix pass: Android 7+ representative devices — automated 5-device fleet suite
      verified 2026-12-27 (A10 11/11, M34 11/11, M35 11/11, A9 10/11, A7 10/11; T8 7/7
      concurrent burst green on all five) AND **owner confirmed all five Android devices
      (Android 7.1.2, 9, 10, 14, 15) functioning as expected through live web browser
      connections (2026-12-27)**.
- [x] Live websites, self-hosted APK & illustrated User Manual (2026-12-27):
      published `https://androidonscreen.com` (landing page, `/download/` hosting signed
      `Android-On-Screen-1.0.0.apk` + `.sha256`, `/privacy/`), `https://app.androidonscreen.com`
      (companion hub, `/manual/`, `/manual/manual.pdf`, `/support/`), and created
      `support@androidonscreen.com`. Offline self-contained copies of the illustrated 25-figure
      User Manual are checked into the repository at [`./doc/manual.html`](doc/manual.html),
      [`./doc/manual.pdf`](doc/manual.pdf), and `doc/manual-assets/` (mirrored live at
      `https://app.androidonscreen.com/manual/`).
- [x] Google Play Store release prep (2026-12-27–28): permanent package ID
      `com.androidonscreen.app`, Android TV `LEANBACK_LAUNCHER` kept with rebranded
      `banner.png`, prominent in-app AccessibilityService disclosure dialog
      (`InputRequestActivity`) with explicit Continue / Decline consent, in-app Privacy Policy
      button (`https://androidonscreen.com/privacy/`), `PRIVACY.md`,
      [`doc/PLAY-STORE-RELEASE.md`](doc/PLAY-STORE-RELEASE.md), Play Store graphics
      (`icon.png`, `featureGraphic.png`, `tvBanner.png`), live phone screenshots, upload
      keystore + gitignored `keystore.properties` configured, signed `app-release.apk` and
      `app-release.aab` built and verified, and `com.androidonscreen.app` + SHA-256 certificate
      fingerprint `Verified` on Android Developer Console. **Remaining owner steps before Play
      Store production launch:** wait for Google Play Console ID verification
      (`askjerdevelopment@gmail.com`), record/upload the 45–60 s unlisted YouTube
      Accessibility/FGS demo video, finish the owner cross-browser matrix pass below, verify
      off-repo keystore backup, and complete Play Console Closed Testing (12+ testers, 14 days).
- [x] M4 hardening sprint (C1–C12, 2026-12-27): all security/stability findings from the
      review closed — vendored noVNC/libvncserver in-tree (`7ee8b49`), audio-WS WiFi bind +
      fail-closed LanGuard peer filter (`dd12da7`), nonce/SHA-256 challenge-response auth
      (`e02e925`), browser auth gating + lifecycle events (`d4b6801`), broadcast CME fix +
      exactly-once gone notifications (`b28ab0a`), stuck-mute fix (`58f1de3`), native DENY
      reporting (`924b45c`), RECORD_AUDIO per-flow guard (`0dd39dc`), JVM + Node test
      coverage incl. T10/T10b (`24ceded`), conditional release signing (`19dcc53`), mDNS
      removal (`e73234f`), Plan/docs closure (this commit). 72/72 JVM tests green.
- [x] Priority 2 — UI hardening & cleanup sprint (2026-12-27, `4cce578`): WAN outbound UI
      removed (reverse/repeater buttons + their dialogs gone from MainActivity and the
      layout; MainService still refuses both actions at the chokepoint and now answers
      those intents with EXTRA_REQUEST_ID + success=false + EXTRA_ERROR_REASON so external
      callers never hang); UI-side mandatory start gates (empty password → inline error +
      focus + dialog; port enforced 1100–65534 so the derived HTTP/audio ports stay valid —
      no more silent −1 "inbound disabled" saves, legacy <0 normalizes to the default port
      on display); MainService refusal reasons (no password / no WiFi / peer-filter / bind /
      already-running) broadcast via EXTRA_ERROR_REASON and shown in a dialog instead of
      failing silently; interface spinner replaced by a read-only "WiFi (LAN-only)" display;
      audio switch disabled while the server is running; 15 dead WAN strings removed from
      the default locale + 16 translations (239 entries). Verified: 72/72 JVM green and the
      five-device suite on the new build (results in the changelog below).

- [x] Priority 3 — Branding, CI, fastlane, docs & Android 7 web fix (2026-12-27):
      (1) Fixed Android 7 web page failure ("noVNC encountered an error:" + unstyled DOM):
      replaced `libvncserver/src/libvncserver/httpd.c`'s single-`httpSock` handler with a
      bounded multi-threaded server (up to 32 workers) sending `Content-Length` + proper MIME
      types + `shutdown(SHUT_WR)` peer-drain before `close()` (eliminates both concurrent
      browser `ECONNRESET` drops and Android 7's Linux 3.18 `FIN_WAIT_1` orphan truncation at
      13,068 bytes), plus added `httpListenSock`/`httpListen6Sock` to `listenerRun`'s `select()`.
      (2) Fixed multi-client `ConcurrentModificationException` in
      `AosAudioWebSocketServer.broadcastToClientsLocked` (`it.remove()` instead of
      `mClients.remove()`, covered by `AosAudioBroadcastTest`); added service-side port range
      check (`PORT_MIN..PORT_MAX`) in `MainService.vncStartServer` and persisted legacy-port
      normalization in `MainActivity.onCreate`.
      (3) Hidden-when-unsupported audio UX: `noVNC/app/aos-audio.js` hides `#aos-audio-ctrl`
      and `#aos-audio-badge` until `hello.supported === true`, detaches cleanly without sending
      mute commands on `supported: false` (Android 7–9), and hides audio rows in Android
      Settings below API 29 (`AosAudio` ignores mute commands when capture is unavailable).
      (4) Upstream cleanup: repointed `survey_url` / feedback button to GitHub Issues, fixed
      broken `bk138/Android-On-Screen` URL across all 16 localized `strings.xml` files, removed
      upstream `.github/FUNDING.yml`, updated `.github/ISSUE_TEMPLATE/*` and
      `.github/workflows/ci.yml` (`main` branch, NDK/CMake install, `audio-ui-test.js`,
      `testDebugUnitTest`, Debug + Release builds), updated `fastlane/` for Android-On-Screen,
      and synced `README.md`, `doc/LICENSES.md`, and `Plan.md`.

#### M4 manual acceptance checklist (owner pass, once per browser)

Run on the target browser against an Android 10+ device (e.g. A10 at `192.168.0.64`,
password `q`) and one pre-Android-10 device (e.g. A7 at `192.168.0.188` or A9 at
`192.168.0.70`):

1. **Connect (Android 10+ & Android 7/9)** — open `http://<ip>:5800/` → redirects to
   `vnc.html`, loads with full CSS/UI (no raw DOM / error screen), autoconnects, password
   prompt appears; wrong password is refused; correct password connects and framebuffer +
   input work.
2. **Audio UI on Android 10+** — no audio controls appear before login; after VNC auth
   succeeds, audio selector + badge appear, and audio is heard in the browser once a page
   click happens (autoplay gesture).
3. **4-mode selector (Android 10+)** — click each of mute/phone/both/client in turn: phone
   audio follows the expected half of each mode, browser audio follows the other half;
   reload → the selected mode is restored and re-applied without re-clicking.
4. **Disconnect cleanup (Android 10+)** — close the tab (or press Disconnect): phone audio
   returns within ~1 s; audio controls hide cleanly on disconnect.
5. **Unsupported devices (Android 7 & 9)** — connect to A7 (`192.168.0.188`) and A9
   (`192.168.0.70`): page loads cleanly with full styling, **zero** audio UI/controls appear
   in the browser, and the phone's own audio is left untouched.

Browser matrix: Chrome/Edge/Firefox (Windows), Chrome/Firefox (Linux), Safari (macOS/iOS),
Chrome (Android); TV browsers best-effort. Expected result on each: items 1–5 pass.

### M5A — Audio streaming (DECIDED: option a, user-approved 2026-12-23) `[x]`

**M5A design (agent, 2026-12-24; complete & owner-verified — see changelog):**
- **Transport:** minimal RFC 6455 WebSocket server in Java (`AosAudioWebSocketServer`,
  java.net sockets only) on **VNC port + 1** (5901 with default 5900). No WS library vendored:
  candidate libs (Java-WebSocket = LGPL-3.0) are incompatible with our GPL-2.0-only choice, and
  we control both endpoints, so a small auditable implementation is the right tradeoff here
  (documented exception to "don't reinvent the wheel").
- **Wire format:** on connect, server sends a JSON **text** frame
  `{"type":"hello","supported":bool,"sampleRate":48000,"channels":2,"bits":16,"codec":"pcm_s16le"}`
  then continuous **binary** frames of ~20 ms PCM (3840 B for 48 k/stereo/s16).
- **Capture:** `AudioRecord` + `AudioPlaybackCaptureConfiguration` (top-level class, API 29+; builder-based API),
  fed from the existing MediaProjection session (MediaProjectionService hook). Android 7–9:
  WS server still runs but reports `supported:false` — the web player shows a muted badge.
  Apps that opt out of capture (DRM) are simply not heard — platform behavior.
- **Client:** `app/aos-audio.js` added to vendored noVNC assets + one injected `<script>` line
  in vnc.html: connects `ws://<host>:<port+1>/`, jitter ring buffer, `AudioContext` playback,
  resume-on-gesture (autoplay policy), status badge. Pure browser APIs, no new JS deps.
- **Testing:** new T10 in the Node test client — hand-rolled WS handshake + frame reader,
  asserts hello JSON + ≥1 binary PCM frame. JVM unit tests for the pure WS framing code.
- **Lifecycle/toggle:** pref `audio` (default on) via existing settings; started with the VNC
  server, stopped with it; `AOS-Audio` log tag throughout.
Upstream droidVNC-NG has no audio channel. Decision: implement audio via
**MediaProjection `AudioPlaybackCapture`** (Android 10+/API 29+; on Android 7–9 the
feature degrades gracefully to no-audio, keeping the 7+ floor intact):
- [x] Capture audio through the existing MediaProjection session (extend the
      projection grant; `AudioPlaybackCaptureConfiguration` builder) — `AosAudioCapturer`;
      device-verified: "recording 48000 Hz, 2 ch, s16le", continuous "streamed N s" logs
- [x] Minimal RFC 6455 WS server + framing unit tests — `AosAudioWebSocketServer`, `AosWsFrame`
      (9 JVM unit tests green: RFC 6455 §1.3 acceptToken vector, round-trips, extended
      lengths, mask strip, unmasked-frame rejection, incomplete-buffer nulls)
- [x] Node test client T10 (audio WS handshake + PCM frames) — handshake 101 +
      Sec-WebSocket-Accept verified on device; caught+fixed two real server bugs
      (Upgrade token is a header not request-line; stale hello for late connectors →
      mutable hello + `setHelloJson`)
- [x] Stream PCM over a **side binary WebSocket** channel (separate from RFB) —
      device-side streaming confirmed in logcat; end-to-end binary frame receipt via T10
      pending the 2026-12-24 network change (see changelog)
- [x] Patch/inject a small Web Audio player into the served noVNC page
      (connect to the audio WS, play via AudioContext) — `app/aos-audio.js` + vnc.html script tag
- [x] Settings toggle (default on where supported; `settings_audio` pref + Defaults field);
      `AOS-Audio` logging throughout
- [x] Full 10/10 test-client run — **achieved 2026-12-24 14:36**: T10 PASS, 5 binary frames
      (38400 B), format 48000 Hz/2 ch/16 bit. (Earlier same-day blockage: phone roamed to a
      different subnet, Vannas_2G; resolved when owner restored the network.)

### M5B — Silence the phone while streaming (owner request 2026-12-24) `[x]`

Owner heard audio on BOTH the phone and the browser and asked to silence the phone while a
browser session is active. Key platform fact (verified against AOSP behavior + three prior
art projects — NectarLink `PhoneQuiet`, PhoneCast, AARE `PhoneMute`): **AudioPlaybackCapture
taps the playback mix at fixed volume, before device volume is applied**, so zeroing
`STREAM_MUSIC` silences the phone's speaker WITHOUT affecting the browser stream. (The stream
MUTE FLAG must not be used — muting silences both the speaker and the capture.)

- [x] `AosPhoneMute` — save `STREAM_MUSIC` volume (committed prefs marker) → set 0; restore
      only if still 0 (user-raised volume wins); `recover()` on `MainService.onCreate` repairs
      a phone left silent by a killed session. `MODIFY_AUDIO_SETTINGS` permission added.
- [x] Automatic policy in `AosAudio` (facade): mute when (setting on AND capture active AND
      ≥1 WS client connected); un-mute when any condition clears, on `stop()`, and on
      projection loss. WS server gained `ClientJoinedListener` + TEXT-frame command dispatch.
- [x] Browser control: `aos-audio.js` adds a "phone: 🔇/🔊" button sending
      `{"cmd":"mute","on":bool}` (per-session override); device broadcasts authoritative
      `{"type":"mute","on":bool}` so all players sync.
- [x] App settings UI: new "Audio Streaming" + "Silence Phone While Streaming" switches in
      MainActivity (the `settings_audio` pref previously had no UI at all); mute row tracks
      the audio row; live re-evaluation via `onMuteSettingChanged()` (same process).
- [x] **Bug found & fixed during verification:** the WS server's 15 s read timeout dropped
      healthy idle browser connections every 15 s (browsers send nothing on an idle WS) —
      pre-M5B this caused subtle audio dropouts + reconnects; post-M5B it flapped the phone
      volume. Fix: `setSoTimeout(0)` after handshake; dead clients reaped by failed writes in
      broadcast. Verified: 90+ s stable connection, continuous streaming.
- [x] **Owner-verified end-to-end:** "Connecting through the browser, audio only comes out of
      the browsing device. Closing the browser tab, the audio comes out of the Android device."
      Logcat evidence: connect → `SILENCING phone (media volume 15 → 0)`; disconnect → restore.

### M5 — Nice-to-haves (backlog, discuss later) `[x]` — closed for v1.0, decisions 2026-12-27
- [x] mDNS name (`http://myphone.local:PORT`) — **CLOSED for v1.0 (owner decision 2026-12-27):
      IP + QR only.** The whole mDNS path was REMOVED in the hardening sprint C11 (`e73234f`):
      NSD registration, self-resolve/PTR fallback chain, the hand-rolled PTR query, the
      connect-card `.local` line, `getMdnsHostname`, and the README `.local` claim. The connect
      card's IP URL + QR satisfies R3. `tools/mdns-probe/` stays in-tree as a diagnostic tool.
      Original findings, kept for the record:
      the platform mDNS daemon holds UDP 5353 exclusively — our own responder socket fails
      `bind(5353)` with `SocketException: already bound` even with SO_REUSEADDR (SO_REUSEPORT
      via reflection untried; even if it bound, the kernel would load-balance queries away
      from the platform responder and could degrade other apps). Host probe
      (`tools/mdns-probe/probe.py`) shows Q730 advertising `Android.local`, X210/A7 not
      answering PTR at all, and `net.hostname` not matching the advertised name; browser-side
      `.local` resolution is also unreliable (responders ignore non-5353-sourced queries).
- [x] Optional TLS (self-signed warning tradeoff vs. LAN threat model) — **DEFERRED past 1.0
      (owner decision 2026-12-27): v1.0 ships plaintext HTTP/WS on the trusted LAN** (Q6
      accepted). Do not implement for v1.0; if revisited post-1.0, prefer a user-supplied cert
      over the self-signed-warning UX.

---

## 6. Risks & Open Questions

| # | Item | Notes / decision needed |
|---|------|------------------------|
| Q1 | ~~Fork strategy~~ — **RESOLVED**: vendored full source tree here; upstream kept as `upstream` remote for future merges | Done 2026-12-23 |
| Q2 | ~~JDK 25 vs. upstream AGP/Gradle versions~~ — **RESOLVED**: Gradle 9.8.0 / AGP 9.5.1 / JDK 25 all compatible; NDK pinned to 28.2.13676358 | Done in M0, 2026-12-23 |
| Q3 | ~~Min Android SDK version to keep~~ — **RESOLVED**: owner decision 2026-12-24 — target **Android 7 (minSdk 24) through latest** | Audio degrades gracefully below API 29 (M5A) |
| Q4 | ~~AccessibilityService toggle acceptable?~~ — **RESOLVED/accepted**: owner enabled it and has been using full remote control since 2026-12-23 | Standard non-root mechanism (same as upstream); the grant persists across reboots — no need to re-enable each session |
| Q5 | ~~MediaProjection consent prompt on server start~~ — **RESOLVED/accepted**: owner decision 2026-12-27 — standard MP flow ships as-is | One tap per start/update is the accepted cost; adb workaround excluded by R6. Observations recorded 2026-12-24/25 (grant survives service restart + reinstall; update install re-prompts) |
| Q8 | ~~Background-Activity-Start restriction blocks the chain from the background~~ — **RESOLVED/accepted**: owner decision 2026-12-27 — foreground launch-first is the supported flow | Real users launch the app, then it starts — dialogs always appear. adb-driven tests use launch-MainActivity-first (verified on the A10). Notification-driven background launch prompt: post-1.0 backlog, not needed for v1.0 |
| Q6 | ~~Plaintext HTTP on LAN (no TLS)~~ — **RESOLVED/accepted**: owner decision 2026-12-27 — plaintext LAN is accepted for v1.0 | VNC payload itself is unencrypted upstream too; LAN threat model accepted. TLS deferred past 1.0 (see M5 backlog); do NOT implement for v1.0 |
| Q9 | ~~Vendoring strategy for noVNC/libvncserver~~ — **RESOLVED**: owner decision 2026-12-27 — vendor in-tree | Both moved from submodules to regular directories in C1 (`7ee8b49`); libjpeg-turbo is the sole remaining submodule. Final vendored SHAs recorded in the C1 changelog entry below |
| Q7 | ~~Browser-only Windows/Linux clients~~ — **RESOLVED**: owner reconfirmed browser-only (R2); no launcher app wanted | All client work (M5A/M5B) ships as served web assets |

---

## 7. Changelog of this document

- **2026-12-23** — Initial plan: environment audit, component research
  (droidVNC-NG chosen), architecture, milestones M0–M5, open questions. Planning phase.
- **2026-12-23** — First debug APK built successfully; namespace rebranded to
  com.androidonscreen.app; installed on ZA223F9B62; attention-beep channel verified
  end-to-end (app = sound player, launched via adb with aos_beep extra).
- **2026-12-23** — Added `tools/logcat-capture.sh`: per-device prefiltered logcat
  capture to `logs/` (gitignored), motivated by small ring buffers on older test
  devices. Established `AOS-*` log-tag convention for all app code we write.
- **2026-12-23** — Test device verified via adb (Moto G 5G 2024, serial ZA223F9B62,
  Android 15). Added `tools/device.sh`: serial-resolving adb wrapper used by all future
  build/install/debug calls so multi-device setups need no changes.
- **2026-12-23** — **End-to-end success**: user controlled the test device from a desktop
  browser via the app's built-in noVNC page (full remote control). Agent verified ports
  (:5900 RFB banner, :5800 HTTP 200). Fixed upstream NPE in `InputService.onAccessibilityEvent`
  (null source node events from SystemUI now skipped with `AOS-Input` log instead of throwing
  a caught NPE on every event). Audio absence confirmed as an upstream limitation, logged in
  M5 backlog for a user decision.
- **2026-12-23** — GitHub connected via SSH key (user: AskJer). Vendored droidVNC-NG
  v2.22.3 + submodules into repo; created `main`; pushed to
  github.com/AskJer/Android-On-Screen. Rewrote README.md (project identity, architecture,
  credits); confirmed GPL-2.0-only licensing across components. Q1 resolved. Next: first
  debug build with local toolchain.
- **2026-12-24** — **T6/T7 resolved; test client 9/9.** Root-caused the "no framebuffer
  update" failure to three wire-format bugs in the new Node test client (ClientInit is a
  single shared-flag byte in this fork; SetEncodings type is 2 not 0; PointerEvent has no
  pad byte / KeyEvent type byte was 0), plus a rect-header parse bug (12 bytes, encoding
  at offset 8). Key enabler: extended the logcat capture prefilter to the native
  `droidvnc-ng (native)` tag — device-side rfbLog was the ground truth. Full pipeline now
  verified headlessly: auth → ServerInit → 1.27 MB Raw framebuffer → input injection
  (device-side InputService confirmation) → clean disconnect. Audio decision recorded:
  option (a) AudioPlaybackCapture, promoted to milestone M5A.
- **2026-12-24** — **M1 security core implemented & verified on-device.** (1) `LanGuard.java`
  (pure Java, JVM-unit-testable) computes the LAN CIDR table; `LanGuardTest.kt` 15/15 green.
  (2) Native: `peerFilterHook` added to rfbScreenInfo (rfb.h), enforced right after accept() in
  libvncserver main.c `listenerRun()` and httpd.c `httpCheckFds()`; fail-closed filter +
  `nativeVncSetPeerFilter` JNI implemented in droidvnc-ng.c with `AOS-LanGuard` logging.
  (3) MainService.java: single chokepoint — all native start/rebind renamed `native*` and wrapped
  by Java `vncStartServer()`/`vncRebindInterface()` enforcing password gate, WiFi-only bind and
  filter-table push; rebind watcher now tracks the WiFi interface. On-device verification:
  `EXTRA_INTERFACE ''` auto-resolved to wlan0, table `[127.0.0.0/8, ::1/128, fe80::/10, fc00::/7,
  192.168.0.0/24]` installed, test client 9/9, ALLOW lines for both ports in logcat, and
  empty-password start REFUSED (`AOS-AuthGate`). WAN strip finished same day: reverse/repeater UI
  hidden + service refuses both actions; test client re-verified 9/9 afterwards. **M1 complete.**
- **2026-12-24** — **Attention-beep moved off the app (owner request).** Removed the
  `aos_beep` extra + `res/raw/beep.wav` + MediaPlayer code from MainActivity; `tools/beeper.sh`
  now plays `tools/assets/beep.wav` directly on the host (paplay/pw-play/ffplay/aplay fallback).
  The app no longer contains any beep code. Verified working from the host.
- **2026-12-24** — **M5A audio streaming implemented (option a), device-verified up to the
  final end-to-end run.** New package `audio/`: `AosWsFrame` (pure RFC 6455 codec, 9 JVM tests
  green incl. spec acceptToken vector), `AosAudioWebSocketServer` (port = VNC+1, mutable hello,
  broadcastText/broadcastPcm), `AosAudioCapturer` (AudioPlaybackCapture 48 k/stereo/s16),
  `AosAudio` facade (prefs toggle `settings_audio`, projection hooks). Integration: MainService
  starts audio in the `vncStartServer` chokepoint + stops in onDestroy; MediaProjectionService
  notifies projection ready/stopped. Web side: `app/aos-audio.js` (Web Audio player, jitter
  buffer, autoplay-gesture resume, status badge) injected into vendored vnc.html. Node test
  client T10 added. On-device: WS handshake 101 + accept verified (T10 caught two real server
  bugs, both fixed), capture recording confirmed ("48000 Hz, 2 ch, s16le" + periodic
  "streamed N s"). **Blocked on final 10/10 run:** phone roamed onto Vannas_2G (192.168.1.x),
  host is on 192.168.0.x — different subnets, LAN-only policy correctly isolating; owner
  beeped via host beeper.sh, awaiting network fix to re-run.
- **2026-12-24** — **M5A complete: test client 10/10 and browser audio pipeline fixed.**
  After the phone returned to 192.168.0.x, the full run passed (T10: WS handshake + 5 binary
  frames, 38400 bytes @ 48 kHz/stereo/s16). Owner then reported a browser error
  (`NotSupportedError: createBuffer … 0 frames` at aos-audio.js:128): with
  `ws.binaryType="arraybuffer"` the event data IS an ArrayBuffer, so the old `buf.buffer`/
  `buf.length` access produced a zero-length Int16Array view. Fixed with a direct
  `new Int16Array(ab)` + degenerate-chunk guard, hot-patched onto the running device via
  run-as (avoiding a reinstall that could disturb the MediaProjection grant); device now
  serves the fixed file. **Submodule follow-through:** `vnc.html`/`aos-audio.js` live behind
  symlinks into the `noVNC/` submodule, so parent commit ab8550c did not actually capture
  them (message overstated; tree is now consistent). Committed inside the submodule
  (noVNC `1a1b502`: audio player + fix + vnc.html injection) and recorded the new submodule
  SHA in the parent (`3ad9721`). Not pushed — owner has not requested a push, and pushing
  noVNC changes would first require forking noVNC (ask owner if/when that comes up).
  **Awaiting owner confirmation** that browser audio plays after a hard reload (Ctrl+Shift+R)
  and a page click (autoplay gesture); status badge should read `audio: on`.
- **2026-12-24** — **M5B complete, owner-verified: browser-only audio while connected.**
  Owner confirmed browser audio after hard reload, then asked to silence the phone while a
  browser session is active. Implemented `AosPhoneMute` (save `STREAM_MUSIC` → 0 → restore,
  with committed crash-recovery marker + `MainService.onCreate` repair) exploiting the fact
  that AudioPlaybackCapture taps the mix at fixed volume before device volume is applied.
  Automatic policy in `AosAudio` (mute when capture active + ≥1 WS client; unmute on
  disconnect/stop/projection-loss), browser mute-override button over the existing WS TEXT
  channel, and two new settings switches (Audio Streaming + Silence Phone While Streaming —
  the former had no UI before). Found and fixed a latent bug during verification: the WS
  server's 15 s read timeout dropped idle browser connections every 15 s (audio dropouts
  pre-M5B, volume flapping post-M5B) — now `setSoTimeout(0)` post-handshake, dead clients
  reaped by failed broadcast writes. Verified live: connect → `SILENCING (15 → 0)`, 90+ s
  stable stream, disconnect → restore. Owner: "audio only comes out of the browsing device"
  while connected; phone audio returns when the tab closes.
- **2026-12-24** — **Plan.md checkbox audit (owner request).** Marked M0 complete (all items
      were done since 2026-12-23 but the header still said in-progress); refreshed the stale
      "implementation in progress" note on M5A; fixed a changelog line-join; resolved open
      questions Q2/Q3/Q4/Q7 (Q5 annotated with the grant-persistence observation). M2/M3/M4
      and the M5 backlog remain genuinely open.
- **2026-12-24** — **Credentials-timeout fix (owner-reported: noVNC dialog died ~5 s in).**
  Root cause confirmed empirically, not just by code reading: `rfbMaxClientWait = 5000` in
  `droidvnc-ng.c` JNI_OnLoad bounds every `rfbReadExact`; the browser (noVNC) lands on the
  Tight-channel security path (type 16) where the VNC-auth response is read *synchronously*
  in the security handler, so a user who takes >5 s typing a password got their connection
  dropped (logcat 12-24 18:17: `ReadExact: select timeout` exactly 5.0 s after challenge).
  Raw-TCP clients never hit this (blocking recv, select-timeout path unreachable) — which is
  why only browsers were affected. Raised to 30000 ms (upstream libvncserver default 20000;
  the reverse/repeater worker-thread constraint that motivated 5000 is moot since M1
  disabled those WAN features). New probe `tools/test-client/auth-timeout-probe.js`
  (WebSocket transport, faithful to the browser path) verified: pre-fix drop at 4.3 s,
  post-fix tolerance 29.3 s. Full client suite re-run: 10/10.
- **2026-12-24** — **Audio WS hello-ordering fix (found by T10 regression).** The audio WS
  server added new clients to the broadcast group *before* sending their hello frame, so the
  M5B mute-policy broadcast triggered by `onClientJoined` could overtake the hello and
  desync players/tests. Reordered: hello → join group → notify listener. Test client T10
  also hardened to skip non-hello text frames. Suite back to 10/10.
- **2026-12-24** — **Docs: universal-browser scope (owner request).** README + Plan.md now
  present Android-On-Screen as "any screen with a modern web browser": Windows, macOS
  (Apple Mac), Linux, Chromebook, Android/iOS phones & tablets, and smart TVs with browsers
  (with an honest caveat about TV browser limitations). R2, architecture diagram, M4 test
  matrix, and walkthrough wording broadened to match.
- **2026-12-25** — **Three-device test environment brought fully up (M3 progress).** Fresh
  reinstall on Blackview BV5500Pro (A9), LG Stylo 6 (A10), LG X210 (A7); all permission chains
  operated screen-by-screen (screencap + `input tap`); connect card (URL + QR + Copy) verified
  on all three; Node suite 9/10 per device (T10 audio: expected-fail on A7/A9, follow-up on A10).
  Diagnosed and worked around the Android 10 Background-Activity-Start block that silently
  swallowed the A10's permission dialog when started from the background service (launch the
  app first, then ACTION_START — see Q8). Fixed a real A7 crash found via dropbox: the audio WS
  accept thread used `java.util.Base64` (API 26+) → `NoClassDefFoundError` killed the whole
  process on Android 7; replaced with an inline RFC 4648 encoder (keeps `AosWsFrame` JVM-testable).
  Added `AosApplication` file-backed crash reporter (`files/crash-log.txt` via run-as) because
  the X210's logd is dead (logcat returns nothing — use `dumpsys dropbox --print data_app_crash`
  there). Hardened `MainService`: `mChainInProgress` guard ignores redundant ACTION_START while a
  permission chain is live (the A10 double-start teardown quirk); deduped the double mDNS PTR
  lookup. mDNS `.local` item investigated and timeboxed (platform daemon owns 5353; graceful
  IP-only degradation is the shipped behavior — see M5).
- **2026-12-25** — **M2 complete — URL-first UX (R3).** Connect card (large selectable URL +
  Copy button + QR via zxing 3.5.3) tops the main screen while the server is active; IP changes
  and reconnects handled through the existing network callback path; status line tracks client
  count. New `AosEventLog` ring buffer + native `aosReportBlocked()` DENY hook put connects,
  disconnects and LAN-blocked peers into an on-device "Connection activity" log, transported
  over the existing ACTION_GET_CLIENTS broadcast (`EXTRA_EVENTS`). 7 new JVM unit tests
  (AosEventLog round-trip/ring-cap/garbage-tolerance) + 3 QR-encoding tests, all green;
  on-device verified via screencap (card, QR, status, log entries); full Node suite still 10/10.
- **2026-12-26** — **Plan.md catch-up for the post-12-25 audio commits.** Two commits landed
  after the last document refresh and are now reflected above: `8543dc2` (retry
  playback-capture when a WS client joins; per-format fallback chain 48k/44.1k × stereo/mono
  with per-attempt diagnostics) and `d4897e8` (declare + request RECORD_AUDIO — hard
  prerequisite of AudioPlaybackCapture; without it AudioFlinger denies the loopback record
  track, app-op 27, and A10 audio never starts). The A10 "AudioRecord state=0" follow-up from
  the 12-25 run is closed by d4897e8 (M4 note updated).
- **2026-12-26** — **A9 test device recovered; three-device suite re-verified.** The A9
  (Blackview BV5500Pro) had been left with a stuck permission chain since the 12-25 update
  install: the `mChainInProgress` guard ignored every subsequent ACTION_START and the
  accessibility service had been un-bound by the update. Recovery: force-stop to reset the
  guard, then re-run the chain screen-by-screen. The a11y step needed the system-settings UI
  toggle OFF→ON **plus a device reboot** — on this ROM neither a settings write nor the UI
  toggle re-triggers the AMS bind mid-session, but boot binds the persisted
  `enabled_accessibility_services` value; afterwards `postResult: a11y enabled` and the chain
  completed (storage + MediaProjection consent taps). Ports 5900/5800 live again. Node suite
  re-run on all three devices: A10 **10/10** (audio WS streaming, 38400 B), A7 **9/10**,
  A9 **9/10** (T10 expected-fail below API 29). Tooling: `tools/logcat-capture.sh` prefilter
  extended to `InputRequestActivity` — its logs had been invisible during this diagnosis.
- **2026-12-26** — **M3 tab title + new-build rollout.** Browser tab title rebranded (see M3
  checkbox; submodule commit `59779c6`, local only — fork decision still pending). New APK
  built and installed on A10 and A9; A7 was offline (USB detached, no route at 192.168.0.188)
  and still serves the old build. Post-install verification: A10 10/10, A9 9/10; both serve
  `<title>Android-On-Screen</title>` and the new `ui.js`. Notable finding: after a force-stop
  to reset the stuck chain, the a11y **settings-UI toggle bound AMS this time without a
  reboot** (`InputService: onServiceConnected` fired live) — the earlier "reboot required"
  applied to the settings-write path; keep the reboot as fallback. Per-device access keys
  differ: A10's is in its persisted start intent (`run-as … shared_prefs`), A9's is the one in
  the test-env notes — don't mix them up when re-sending ACTION_START extras.
- **2026-12-26** — **Root landing page (bare share URLs).** `/` previously 404'd (libvncserver
  httpd.c maps it to `/index.vnc`, which didn't exist). New `noVNC/index.vnc` (submodule
  `2818d9c`, local only) drops any incoming GET params and `location.replace()`s to
  `vnc.html?autoconnect=true&show_dot=true&host=<location.hostname>&port=<http-port − 100>` —
  params self-populated from the serving location, so IPs and `.local` mDNS names both work.
  MainActivity connect-card / QR / share-link / mDNS URLs are now the bare root
  (`http://<host>:5800/`); the old long URLs keep working. Verified on all three devices
  (root 200 text/html + redirect present; suite: A10 10/10, A9 9/10, A7 effectively all-pass —
  one transient T8 ECONNRESET, in-suite retry passed; T10 expected-fail on A7/A9). A7 came
  back online and was updated too. Notes: Android 7's `am` has no `start-foreground-service`
  (use `am startservice`); A7's MP-consent dialog sits higher than expected — tap via
  `uiautomator dump` bounds, not scaled screenshot coords.
  **Same day, hotfix (`2f5b762`, submodule local):** the redirect had the port arithmetic
  inverted (`- 100`); VNC port = HTTP port **+ 100** (5800 → 5900). Owner caught it: port
  5700 serves the libvncserver placeholder page with no password prompt, 5900 is the real
  VNC/WS port. Rebuilt, reinstalled, all three devices re-verified (root redirect →
  `port=5900`; suites at baseline: A10 10/10, A9 9/10, A7 effectively all-pass).
 - **2026-12-26** — **4-mode audio output selector (owner request).** Replaced the single
   M5B phone-mute button in `noVNC/app/aos-audio.js` with a 4-segment control
   (**mute / phone / both / client**) bottom-right above the status badge. It composes the
   two existing switches: the phone half drives the device's session mute override
   (`{cmd:"mute",on}` over the audio WS, authoritative `{"type":"mute"}` broadcast back),
   the browser half gates a new master `GainNode` (instant cut, no resync needed) and stops
   queuing PCM while silent. Nothing is selected until the device reports its real state
   (then the matching segment lights up); a click persists per host in localStorage
   (`aos-audio-mode-<host>`) and is restored + re-sent on reload. No server-side changes
   needed. New headless smoke test `tools/test-client/audio-ui-test.js` (shimmed DOM/WS/
   Web Audio; 22 checks: inference, cmd payloads, gain gating, persistence, reload flush)
   — all pass. Verified on-device: all three rebuilt + chains re-run, served JS confirmed
   on all three, A10 suite 10/10 (T10 audio PASS). Owner browser pass still pending for
   the actual clicks.
 - **2026-12-27** — **Vendored noVNC + libvncserver in-tree (owner decision; M4 hardening
   sprint C1).** Both had been git submodules carrying local, unpushed commits; the owner
   decided to vendor rather than fork so the v1.0.0 repo is self-contained. Final vendored
   content = the submodule trees at their final SHAs (history dropped): noVNC
   `3b7e51b6e18bba87405be02dcfbbda43269224ba` (upstream v1.3.0 + our M5A audio player,
   landing page, port arithmetic), libvncserver
   `9ee28b09a44111c269cb5a9941b61fb1f0fc00e4` (upstream + `peerFilterHook` LAN filter +
   `rfbCloseClient` concurrency fix). The two nested gitlinks inside libvncserver
   (`webclients/novnc`, `doc/doxygen-awesome-css` — upstream dev/doc deps, not build inputs)
   were flattened into regular files. `libjpeg-turbo/` remains the sole submodule;
   `.gitmodules` reduced accordingly. Asset symlinks (`app/src/main/assets/novnc/*`) and
   the CMake/gradle references are path-based and unaffected. Upstream COPYING/LICENSE/
   AUTHORS preserved; README + `doc/LICENSES.md` updated (clone still needs
   `--recurse-submodules`, now only for libjpeg-turbo).
- **2026-12-27** — **M4 hardening sprint C2–C12 (owner-approved final sprint).** Commits, in
  order: `dd12da7` audio WS binds the WiFi IPv4 only + fail-closed LanGuard peer filter with
  `AOS-LanGuard` reporting; `e02e925` server-side nonce/SHA-256 challenge-response auth
  (`AosWsAuth`) gating hello/PCM/join/mute-cmd, fail-closed without a password, 10 s challenge
  timeout; `d4b6801` browser side — pure-JS SHA-256, `aos:vnc-connected`/`aos:vnc-disconnected`
  lifecycle events from ui.js, WS opens only after VNC connect + tears down on disconnect,
  auth-failed stops the retry loop, IPv6-literal + port fixes; `b28ab0a` broadcastFrame:
  iterator-based client removal (no CME), gone notifications fire exactly once per removed
  client; `58f1de3` stuck-mute fix (`computeDesiredMute`, stale manual override cleared when
  the last client leaves); `924b45c` native AF_INET DENY now reports into the connection
  activity log; `0dd39dc` RECORD_AUDIO requested at most once per projection flow (survives
  activity recreation) and skipped entirely when audio is off; `24ceded` tests — 72/72 JVM
  green (AosWsAuthTest known-answer vectors, mute-policy transitions incl. the stuck-mute
  regression, peer-filter fail-closed semantics) + Node clients updated (T10 answers the
  nonce challenge, new T10b wrong-password negative, audio-ui-test rewritten for the gated
  flow with SHA-256 cross-checked against node crypto); `19dcc53` release signing conditional
  on `../keystore.properties` (verified both ways with a throwaway key; keys never committed);
  `e73234f` mDNS path removed (see M5 closure + Q9). Owner decisions recorded in this
  document: Q5 accepted, Q6/TLS accepted for v1.0 and deferred, Q8 accepted, vendoring done,
  M5 closed IP+QR-only. Manual browser-matrix acceptance checklist added to the M4 section —
  the remaining step before v1.0.0 is the owner's browser pass + 4-mode audio click pass.
- **2026-12-27** — **Priority 2 — UI hardening & cleanup sprint (`4cce578`), five-device fleet
  re-verified.** WAN outbound UI removed, UI-side mandatory password/port start gates added,
  MainService refusal reasons surfaced to the UI (EXTRA_ERROR_REASON dialogs), interface
  spinner → read-only "WiFi (LAN-only)", audio switch disabled while running, 239 dead WAN
  string entries removed across 17 locales (details in the M4 bullet above). Fleet expanded
  to five devices with a serial/IP/access-key table added to M3 — the two Motorolas are new
  to the suite and both passed 11/11 on their first run. Owner set the VNC password to `q`
  on all five devices (was `aos-test-123`; acceptance-checklist reference updated). Suite on
  the new build: A10 **11/11**, moto g 5G 2024 **11/11**, moto g play 2024 **11/11**, A9
  **10/11** (T10 expected-fail, API 28), A7 effectively all-pass (T10 expected-fail, API 25;
  T8's first-connection ECONNRESET is an A7 quirk that reproduces before and after a reboot
  and passes on the in-suite retry). **A7 logcat definitively diagnosed and written off:**
  logd runs but creates no log sockets at all (`/dev/socket/` contains no logdw/logdr
  entries, logcat exits 0 with no output; pre-reboot the stale socket also drew avc denials
  `comm="logcat" tcontext=u:r:adbd:s0 tclass=unix_stream_socket`). A reboot (owner-approved)
  does not repair it and the production build blocks root — crash monitoring there stays
  `dumpsys dropbox --print data_app_crash` + `files/crash-log.txt` (both clean today). Bonus
  from the reboot: A7's a11y grant auto-bound at boot and ACTION_START brought the server up
  with zero taps; the post-reboot suite re-run confirms the same baseline.
- **2026-12-27** — **Android 7 web-load fix, hidden audio UI on old devices, P1/P2 gap fixes,
  and Priority 3 (M4 branding, CI, fastlane, docs) completed; five-device fleet re-verified.**
  - **Root-caused and fixed Android 7 broken web page ("noVNC encountered an error:" + raw
    unstyled DOM):** live TCP/kernel inspection (`ss -ti` + `/proc/net/tcp`) proved two
    compounding bugs in `libvncserver/src/libvncserver/httpd.c`: (1) `httpd.c` served only one
    `httpSock` and abruptly closed active connections whenever parallel browser fetches arrived
    (`10/12` `ECONNRESET` on A7), and (2) `httpd.c` called `close()` immediately after writing,
    orphaning sockets with `>13 KB` in flight into `FIN_WAIT_1` (`uid=0`, `sk_socket=NULL`),
    which Android 7's Linux 3.18 kernel with Battery Saver (`Restrict power: true`) stopped
    ACKing past the 10-segment initial window (truncating `vnc.html`, `base.css`, `ui.js`,
    `aos-audio.js` at `13,068` TCP bytes and resetting ~7.2 s later). The old T8 test had
    masked this by double-recording a truncated `13,030`-byte response as both FAIL and PASS.
    Replaced `httpd.c` with a bounded multi-threaded server (up to 32 detached workers), proper
    MIME types, exact `Content-Length`, `shutdown(SHUT_WR)` + peer drain before `close()`, and
    woke `listenerRun`'s `select()` directly on `httpListenSock`/`httpListen6Sock`. Post-fix
    12-parallel burst on A7: **12/12 `HTTP 200`, `complete=true`, exact byte counts in <0.5 s**.
  - **P1/P2 audit fixes:** fixed multi-client `ConcurrentModificationException` in
    `AosAudioWebSocketServer.broadcastToClientsLocked` (`it.remove()` instead of
    `mClients.remove()`, new `AosAudioBroadcastTest`); added `PORT_MIN..PORT_MAX` validation
    to `MainService.vncStartServer` and persisted legacy-port normalization in
    `MainActivity.onCreate`; hardened T8 in `tools/test-client/aos-vnc-test.js` to run a
    7-asset concurrent burst and assert `res.complete` + `Content-Length` + `</html>`.
  - **Audio UI hidden on unsupported devices (owner decision):** `noVNC/app/aos-audio.js` now
    hides `#aos-audio-ctrl` and `#aos-audio-badge` until `hello.supported === true`, never
    sends mute commands when unsupported, and detaches cleanly on `supported: false`;
    `MainActivity` hides the audio settings rows below API 29 and `AosAudio` ignores mute
    commands when capture is unavailable. `audio-ui-test.js` expanded (all 36 checks pass).
  - **Priority 3 M4 polish:** repointed `survey_url` / feedback button to GitHub Issues; fixed
    `bk138/Android-On-Screen` → `AskJer/Android-On-Screen` in all 16 localized `strings.xml`
    files; removed `.github/FUNDING.yml`; updated `.github/ISSUE_TEMPLATE/*`,
    `.github/workflows/ci.yml` (`main`, NDK/CMake, Node + JVM tests, Debug + Release builds),
    `fastlane/`, `.gitignore` (`.kotlin/`), `README.md`, `doc/LICENSES.md`, and `Plan.md`.
  - **Verification:** **74/74 JVM unit tests green**, `audio-ui-test.js` **36/36 green**,
    `assembleDebug` + unsigned `assembleRelease` green across all 4 ABIs, and live five-device
    suite with strengthened concurrent T8: A10 **11/11**, M34 **11/11**, M35 **11/11**, A9
    **10/11**, A7 **10/11** (T10 expected-fail below API 29; T8 `7/7 ok 15348/15348B` on all
    five devices). Owner subsequently confirmed all five Android devices functioning as
    expected through live web browser connections.
- **2026-12-27** — **Google Play Store release prep (`com.androidonscreen.app` v1.0.0):**
  - Owner confirmed release metadata: permanent `com.androidonscreen.app` package ID, keep
    Android TV (`LEANBACK_LAUNCHER`) with rebranded `banner.png`, domain
    `https://androidonscreen.com` + `https://app.androidonscreen.com`, Privacy Policy at
    `https://androidonscreen.com/privacy/`, support email `support@androidonscreen.com`.
  - Extended `tools/make-icons.py` to generate crisp rebranded Android TV `banner.png`
    (320×180), Play Store `icon.png` (512×512), `featureGraphic.png` (1024×500), and
    `tvBanner.png` (1280×720); replaced the remaining upstream "D" notification and Material
    You monochrome vector icons (`ic_notification_normal`, `ic_notification_warn`,
    `ic_launcher_monochrome`) and removed the 8 dead pre-API-21 notification PNGs; captured
    live phone screenshots under `fastlane/metadata/android/en-US/images/phoneScreenshots/`
    and trimmed `short_description.txt` to 71 chars (within Play's 80-char limit).
  - Added in-app **Privacy Policy** button (`MainActivity` + `activity_main.xml`), updated
    About text with website & support email (`autoLink="web|email"`), and upgraded
    `InputRequestActivity` to a Play-compliant prominent **Accessibility Service Disclosure**
    dialog with explicit **Continue** / **Decline** consent and View-Only fallback note.
  - Authored `PRIVACY.md` (ready to publish to `https://androidonscreen.com/privacy/`) and
    `doc/PLAY-STORE-RELEASE.md` (keystore, signed `.aab`, Data Safety, Accessibility +
    Foreground Service declarations, demo video script, and Closed Testing checklist).
  - Verified `audio-ui-test.js` (36/36), `testDebugUnitTest` (74/74), `assembleDebug`,
    `assembleRelease`, and `bundleRelease` (`app-release.aab` with 16 KB aligned `.so` libs
    and rebranded `banner.png`).
- **2026-12-27** — **Live websites, upload keystore, signed release build & illustrated User
  Manual (`1be9a39`, `756bb1c`):**
  - Added `websites/` to `.gitignore` and deployed both Node.js sites on DreamHost VPS:
    `https://androidonscreen.com` (landing page, `/download/` with signed
    `Android-On-Screen-1.0.0.apk` + `.sha256`, `/privacy/`) and
    `https://app.androidonscreen.com` (companion hub, `/manual/`, `/manual/manual.pdf`,
    `/support/`), with `support@androidonscreen.com` active.
  - Configured owner's RSA-4096 PKCS12 upload keystore via gitignored `keystore.properties`,
    built signed `app-release.apk` and `app-release.aab`, and verified `com.androidonscreen.app`
    + SHA-256 certificate fingerprint on the Android Developer Console.
  - Captured 25 step-by-step screenshots across Android 7.1.2, 9, 10, 14, 15 and live browser
    views, generated the illustrated HTML manual and 9-page printable PDF (ReportLab + DejaVu
    Sans), published them to `https://app.androidonscreen.com/manual/`, and committed full
    offline copies at `./doc/manual.html`, `./doc/manual.pdf`, and `doc/manual-assets/`.
- **2026-12-28** — **Remove all boot-time / unattended background startup (`8cc5ec0`, owner
  request) & full documentation sync:**
  - Removed `RECEIVE_BOOT_COMPLETED`, `OnBootReceiver` (`BOOT_COMPLETED`), and
    `OnPackageReplacedReceiver` (`MY_PACKAGE_REPLACED`) from `AndroidManifest.xml` and deleted
    `app/src/main/java/com/androidonscreen/app/autostart/`.
  - Switched `MainService.onStartCommand()` from `START_STICKY` (with unattended null-intent
    auto-restart) to `START_NOT_STICKY` so web services and WiFi access only ever start after
    the user explicitly opens the app and taps Start.
  - Set `Defaults.startOnBoot = false`, removed Start on Boot / Start Delay UI rows and
    managed-config entries from `activity_main.xml`, `MainActivity.java`, and
    `app_restrictions.xml`, rebuilt signed release `.apk` (redeployed to
    `https://androidonscreen.com/downloads/Android-On-Screen-1.0.0.apk`) and `.aab`, and
    updated `PRIVACY.md`, `README.md`, Play listing, and live
    `https://androidonscreen.com/privacy/`.
  - Synced all documentation (`README.md`, `Plan.md`, `doc/PLAY-STORE-RELEASE.md`,
    `doc/Intent-Interface.md`, `doc/Preseed-Preferences.md`, `doc/LICENSES.md`, plus
    `./doc/manual.html`, `./doc/manual.pdf`, and the live hosted manual on
    `https://app.androidonscreen.com/manual/`) to reflect the current v1.0.0 state.
