# Plan.md — Android-On-Screen

> **Road-map document.** Both the human and the agent reference and update this file as
> the project moves forward. Status legend: `[ ]` todo · `[~]` in progress · `[x]` done.

**Project:** Remote-control all of my Android devices from Windows and Linux machines via a
browser (VNC-style onscreen interface), LAN-only.

**Status:** M0 in progress — repo bootstrapped, upstream vendored, GitHub connected

---

## 1. Goals & Requirements

| # | Requirement |
|---|-------------|
| R1 | Android app streams screen + accepts remote input (mouse/keyboard/touch) — VNC style |
| R2 | Client side = **modern web browser only** (Chrome/Edge/Firefox on Windows & Linux). No client software to install |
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

**Open question (resolve in M0):** the upstream project's Gradle/AGP version vs. JDK 25 and
its NDK revision expectations. May need `sdkmanager` to fetch an extra platform/build-tools
pair, or minor Gradle wrapper bumps. All fixes stay inside this repo.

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
   README with LAN setup walkthrough for Windows & Linux users.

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
 Windows/Linux machine (any modern browser — nothing installed)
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

### M0 — Repo bootstrap & baseline build `[~]`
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
- [x] **Attention-beep channel working**: app plays res/raw/beep.wav when launched with
      `--ez aos_beep true` (agent→owner signal; `AOS-Beep` logcat messages verified in
      per-device capture file). tools/beeper.sh for the once-per-minute loop
- [x] Confirm upstream stock behavior on device: VNC server start + built-in noVNC
      browser connection — **user-verified 2026-12-23**: full remote control (touch/mouse/
      keyboard) from a Linux browser at `http://192.168.0.164:5800/vnc.html?autoconnect=true`
      (device WiFi 192.168.0.164/24, same subnet as host 192.168.0.196 — direct LAN path,
      no adb-forward needed). Server checks from agent side: RFB banner on :5900, HTTP 200
      on :5800. **No audio in the browser session — expected**: droidVNC-NG streams screen +
      input only; neither RFB nor upstream has an audio channel (see M5 audio options).

### Debugging workflow (applies to all milestones) `[~]`
- [x] `tools/logcat-capture.sh` — persistent per-device logcat capture: background
      stream per serial → `logs/logcat-<SERIAL>.log`, prefiltered via grep (anchored
      tag match), `-T` prevents ring-buffer replay on restart. Subcommands:
      start/stop/status/tail/clear. Capture for ZA223F9B62 is RUNNING now.
- [x] `logs/` gitignored (local artifacts; may contain connection details)
- [ ] **Logging convention (mandatory in all app code we write):** every diagnostic
      uses `Log.d/w/e("AOS-<Component>", ...)` — e.g. `AOS-LanGuard`, `AOS-AuthGate`,
      `AOS-UrlServer` — so our messages always survive the prefilter. Verbose debug
      messages at decision points (connection accepted/blocked, auth attempts,
      interface binds) are required, not optional.

### M1 — Security requirements (R4, R5) `[ ]`
- [ ] Hard password gate before server start (UI + service-level enforcement)
- [ ] Bind only to active WiFi interface; drop non-WiFi binds
- [ ] Same-subnet RFC 1918 peer filtering (both VNC port and web port)
- [ ] Remove/neutralize WAN-oriented features (repeater mode, port-forward guidance)
- [ ] Unit tests for the subnet/peer-filter logic

### M2 — URL-first UX (R3) `[ ]`
- [ ] Main screen: large live URL + copy button (+ QR code)
- [ ] Handle IP change / reconnect gracefully; "waiting for connection" states
- [ ] Connection attempt log visible on-device (who connected/blocked)

### M3 — Multi-device friendliness `[ ]`
- [ ] Verify two devices on one LAN with distinct URLs from one browser
- [ ] Optional: per-device friendly name in browser tab title / noVNC page title

### M4 — Packaging & docs `[ ]`
- [ ] Rebrand (name/icon), release signing setup (debug for now, release keys later)
- [ ] README: LAN walkthrough for Windows & Linux browser users + Android setup
- [ ] License compliance audit (GPL notices, submodule licenses) 
- [ ] Test matrix pass: Android 7+ representative devices; Chrome/Edge (Windows),
      Firefox/Chrome (Linux)

### M5 — Nice-to-haves (backlog, discuss later) `[ ]`
- mDNS name (`http://myphone.local:PORT`) so users don't need IPs
- Optional TLS (self-signed warning tradeoff vs. LAN threat model)
- Audio streaming (upstream doesn't do it). Options if we add it later:
  (a) MediaProjection `AudioPlaybackCapture` (Android 10+/API 29 only — conflicts with
  Android 7+ floor, so it would be a bonus feature that degrades gracefully to no-audio on
  7–9) streamed as a separate binary WebSocket channel into the noVNC page via Web Audio;
  (b) leave out of scope. **Awaiting user decision.**

---

## 6. Risks & Open Questions

| # | Item | Notes / decision needed |
|---|------|------------------------|
| Q1 | ~~Fork strategy~~ — **RESOLVED**: vendored full source tree here; upstream kept as `upstream` remote for future merges | Done 2026-12-23 |
| Q2 | JDK 25 vs. upstream AGP/Gradle versions | Resolve in M0; wrapper pinning fixes it |
| Q3 | Min Android SDK version to keep | Upstream = Android 7+; recommend keeping 7+ unless a device of yours is older |
| Q4 | Input injection needs the AccessibilityService toggle (user must enable once in Settings) — acceptable? | It's the standard non-root mechanism; upstream does the same |
| Q5 | MediaProjection consent prompt on every server start (Android 10+ limitation) | Upstream documents an adb workaround; adb is excluded by R6, so we live with the per-start prompt (one tap) |
| Q6 | Plaintext HTTP on LAN (no TLS) | VNC payload itself is unencrypted upstream too; acceptable for trusted LAN? If not, revisit M5 TLS |
| Q7 | Windows/Linux "counterparts" — confirmed browser-only, or would you ever want a tiny launcher app later? | Current plan: browser-only per R2 |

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