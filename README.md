## AI Authorship Notice

**Heads-up for the public: this project was designed, written, and is being maintained by an
AI model, not a human programmer.** The human owner (AskJer) directs the project; the code,
architecture decisions, documentation, and this README were produced by the AI agent below.
Upstream components retain their own authorship (see Credits below — droidVNC-NG and
libvncserver are the work of Christian Beier and the LibVNC/libjpeg-turbo/noVNC authors).

The AI agent behind this project, running fully locally (no cloud AI services involved):

| | |
|---|---|
| **Agent** | Bionic (LM Studio) |
| **Model** | Qwen4-35B-A3B (`Qwen4-35B-A3B-UD-Q4_K_S` GGUF, Unsloth dynamic quantization) |
| **Model details** | 56.4B parameters, Q4_K_S quantization (~34 GB), 256K-token context, multimodal input |
| **Inference server** | llama.cpp (Unsloth's build) at `http://127.0.0.1:8080/v1` |
| **GPU** | 2 × NVIDIA Quadro M4000 (8 GB each, 16 GB total VRAM) |
| **CPU** | 2 × Intel Xeon E5-2643 v3 @ 3.40 GHz (12 cores / 24 threads) |
| **RAM** | 128 GB DDR4 (verified: 16 × 8 GB DDR4-2133 modules; OS shows 125 GiB usable) |
| **Host OS** | Linux Mint 22.3 (Zena), kernel 7.0.0-56-generic |

Everything above was verified against the live host system on 2026-12-23.

---

# Android-On-Screen

**Remote-control your Android devices from any modern web browser screen — Windows, macOS
(Apple Mac), Linux, Chromebook, Android or iOS phones and tablets, even smart TVs with
browsers — with nothing but the browser.**

Android-On-Screen means *any* screen with a modern web browser. The Android device serves
its own screen and input interface over HTTP; you open the URL it shows you in your browser
of choice — on a Windows PC, a Mac, a Linux box, a Chromebook, another phone or tablet,
or a smart TV with a browser — as long as it's connected to the same WiFi network, then
authenticate with a password you set on the device, and you're in: full screen view plus
mouse, keyboard, and touch control.

No accounts. No cloud. No client software to install on your device. Nothing leaves your LAN.

> **Project status: v1.0.0 feature-complete, verified across a five-device Android 7–15 fleet,
> signed for release, and live on the web.**
> Built on [droidVNC-NG](https://github.com/bk138/droidVNC-NG) v2.22.3 with this project's
> additions: LAN-only enforcement, mandatory password gate, URL-first UX (bare connect URL +
> QR + on-device connection-activity log), authenticated audio streaming with a 4-mode output
> selector on Android 10+, strictly manual startup (nothing runs at boot), and a multi-threaded
> HTTP server — all implemented and verified across Android 7, 9, 10, 14, and 15.
> Both websites (`androidonscreen.com` and `app.androidonscreen.com`), the self-hosted signed
> APK, the illustrated User Manual (`./doc/manual.html` and `./doc/manual.pdf`), and the signed
> Play Store bundle (`.aab`, package `com.androidonscreen.app` verified on Android Developer
> Console) are ready; Google Play Console ID verification and Closed Testing are in progress.
> See [Plan.md](Plan.md) for the roadmap and [doc/PLAY-STORE-RELEASE.md](doc/PLAY-STORE-RELEASE.md)
> for the Google Play submission status.

- **Website:** https://androidonscreen.com (Direct APK: https://androidonscreen.com/download/)
- **User Manual (offline in repo):** [./doc/manual.html](doc/manual.html) &middot; [./doc/manual.pdf](doc/manual.pdf) (online at https://app.androidonscreen.com/manual/)
- **Support:** https://app.androidonscreen.com/support/ &middot; support@androidonscreen.com
- **Privacy Policy:** [PRIVACY.md](PRIVACY.md) (published at https://androidonscreen.com/privacy/)

## How it works

```
 Your device (Windows / macOS / Linux / Chromebook / phone / tablet / smart TV —
              anything with a modern web browser)
        │  http://<android-ip>:<port>   — same WiFi network only
        ▼
┌───────────────────────── Android device ─────────────────────────┐
│  Built-in HTTP server → serves the noVNC HTML5 viewer +          │
│  WebSocket↔TCP bridge (noVNC, MPL-2.0)                           │
│           ▼                                                      │
│  VNC server (libvncserver, GPL-2.0) — Tight/JPEG encodings,      │
│  password authentication                                          │
│           ▲                                                      │
│  Screen capture: Android MediaProjection API                     │
│  Input injection: Android AccessibilityService                   │
└──────────────────────────────────────────────────────────────────┘
```

Each Android device is its own server with its own URL. Control several devices by opening
several browser tabs.

## Features

**Added by this project:**

- **LAN-only enforcement** — binds to the WiFi interface only and accepts connections solely
  from devices on the same subnet (fail-closed native peer filter); no USB/adb, no
  hotspot/direct-connect mode, no internet exposure paths
- **Mandatory password** — the device refuses to start the server until a password is set
- **URL-first UX** — the connection URL shown large on the Android screen (live-updating,
  copyable, QR code) and an on-device log of connection attempts (who connected, who was
  refused)
- **Audio streaming to the browser (Android 10+)** — device playback audio is captured via
  `AudioPlaybackCapture` and streamed over an authenticated WebSocket (`VNC port + 1`) to the
  noVNC page, with a 4-mode output selector (**mute / phone / both / client**) that can
  silence the phone's speaker while streaming and automatically restores it on disconnect.
  On Android 7–9 (where `AudioPlaybackCapture` does not exist), all audio controls are hidden
  and the device's audio is left untouched.

**Inherited from the droidVNC-NG foundation:**

- Live screen streaming with optional server-side scaling
- Remote mouse, keyboard, and touch control (input via AccessibilityService; enable once in
  Android Settings)
- Built-in noVNC browser client — no VNC viewer installation needed
- Password-protected VNC authentication
- Screen scaling, per-client cursors, clipboard sharing (text)
- Keyboard shortcuts for Home / Back / Recents / Power / volume
- Strictly user-initiated — nothing starts at device boot or app update; web services and
  WiFi access begin only after you open the app and tap **Start**

Post-1.0 backlog (see [Plan.md](Plan.md)): optional TLS (plaintext on a trusted LAN is the
accepted v1.0 tradeoff).

## Quick start (LAN walkthrough)

**On the Android device** (one-time setup):

1. Install the app and connect it to WiFi on your LAN.
2. Open **Android-On-Screen**, set a **Password** in Settings (required — the server will not
   start without one).
3. Grant the permissions the dashboard lists: **Screen Capturing** (tap the row, accept the
   Android prompt) and **Input** (enables the Accessibility Service — one-time grant, it
   persists across reboots).
4. Press **Start**.

**On any computer/TV/phone with a modern browser** (Windows, macOS, Linux, Chromebook,
iPhone/Android/iPad, smart TV — nothing to install):

1. Make sure it is on the **same WiFi network** as the Android device.
2. Read the URL off the Android screen — it looks like `http://192.168.1.42:5800/` — or tap
   **Copy URL**, or scan the QR code with your phone's camera. Opening the root URL
   automatically redirects into the noVNC client with the right host and VNC port.
3. Open it in your browser and enter the password you set on the Android device.
4. You now have full screen + input + (on Android 10+) audio control from that browser. On
   Android 10+, use the bottom-right **audio out** selector (**mute / phone / both / client**)
   to choose where sound plays.

> **Privacy note on `RECORD_AUDIO` (Android 10+):** Android requires the `RECORD_AUDIO`
> runtime permission to activate `AudioPlaybackCapture` (capturing the device's own playback
> mix). Android-On-Screen **never records the physical microphone**; if you decline the prompt
> or disable Audio Streaming in Settings, screen and input control still work normally.

Devices that only speak raw VNC (a desktop VNC viewer) can also connect directly to port
**5900** — but browsers are the intended client. Multiple devices? Open multiple tabs; each
Android device has its own URL.

## Requirements

**Android device**

- Android 7.0 (Nougat) or newer
- Connected to WiFi on the same LAN as your computer
- One-time setup: grant screen-capture consent (MediaProjection prompt each time the server
  starts, per Android's privacy model) and enable the app's Accessibility Service for input

**Controlling device** — anything with a modern web browser:

- Windows, macOS (Apple Mac), Linux, Chromebook — Chrome, Edge, Firefox, Safari, Brave, Opera…
- Android and iOS/iPadOS phones and tablets — use the browser you already have
- Smart TVs with a built-in browser (works, but TV browsers vary widely in performance and
  keyboard support — treat them as a convenience, not the primary experience)
- Network access to the Android device on the local LAN (that's all)

If it renders modern web pages, it can drive your Android device.

## Building from source

You need:

- JDK 17+ (developed against OpenJDK 25)
- Android SDK with NDK (the native libraries — libvncserver, libjpeg-turbo — are compiled
  for Android via the NDK)
- Git with submodule support (only `libjpeg-turbo/` is a submodule; `noVNC/` and
  `libvncserver/` are vendored in-tree)

```bash
git clone --recurse-submodules git@github.com:AskJer/Android-On-Screen.git
cd Android-On-Screen
./gradlew assembleDebug        # build the debug APK
# APK lands in app/build/outputs/apk/debug/
```

Install on your device via `adb install` or by copying the APK, then grant the permissions
the app requests on first launch.

## Credits & components

This project stands on the shoulders of excellent open-source software:

| Component | Role | License |
|-----------|------|---------|
| [droidVNC-NG](https://github.com/bk138/droidVNC-NG) (Christian Beier) | Foundation: Android VNC server app (v2.22.3) | GPL-2.0-only |
| [libvncserver](https://github.com/LibVNC/libvncserver) | VNC protocol server library | GPL-2.0 |
| [libjpeg-turbo](https://github.com/libjpeg-turbo/libjpeg-turbo) | Fast JPEG encoding (Tight VNC) | IJG / BSD-style (see `libjpeg-turbo/LICENSE.md`) |
| [noVNC](https://github.com/novnc/noVNC) | HTML5 browser VNC client (v1.3.0, vendored in-tree) | MPL-2.0 |
| [ZXing](https://github.com/zxing/zxing) `core` | QR code rendering of the connect URL | Apache-2.0 |
| Android MediaProjection / AccessibilityService | Platform screen capture & input injection | — (Android SDK) |

Full source for all components is included in this repository (noVNC and libvncserver
vendored in-tree, libjpeg-turbo as a submodule at a pinned SHA), so the complete
corresponding source is always available per the GPL.

## License

**GPL-2.0-only** — same license as the upstream droidVNC-NG project, which this repository
vendors and modifies. See [COPYING](COPYING) for the full license text and
[doc/LICENSES.md](doc/LICENSES.md) for the component-by-component license audit.

In short: you are free to use, modify, and redistribute this project, including commercially,
provided that redistributed versions remain GPL-2.0 open source and include their source.

## Documentation & Roadmap

- **User Manual (HTML):** [./doc/manual.html](doc/manual.html) — Complete self-contained offline walkthrough with 25 live screenshots across Android 7.1.2, 9, 10, 14, and 15 plus browser sessions (also hosted at https://app.androidonscreen.com/manual/)
- **User Manual (PDF):** [./doc/manual.pdf](doc/manual.pdf) — Printable 9-page illustrated PDF edition (online at https://app.androidonscreen.com/manual/manual.pdf)
- **Roadmap:** [Plan.md](Plan.md) — Environment audit, milestone history (M0–M5), architecture decisions, and acceptance checklist
- **Privacy Policy:** [PRIVACY.md](PRIVACY.md) — Published at https://androidonscreen.com/privacy/
- **Play Store Release Guide:** [doc/PLAY-STORE-RELEASE.md](doc/PLAY-STORE-RELEASE.md) — Keystore, signed `.aab`, Play Console declarations, and rollout checklist
- **License Audit:** [doc/LICENSES.md](doc/LICENSES.md) — Component-by-component GPL-2.0-only compliance audit
- **Automation & Preseeding:** [doc/Intent-Interface.md](doc/Intent-Interface.md) · [doc/Preseed-Preferences.md](doc/Preseed-Preferences.md)
