# License & Attribution Audit

Android-On-Screen is **GPL-2.0-only** (see [COPYING](../COPYING) at the repository
root). This document audits every component's license, its compatibility with
GPL-2.0-only distribution, and where its notices live.

Last audited: 2026-12-28 (v1.0.0 release prep).

## First-party code

| Component | Location | License | Notes |
|---|---|---|---|
| Android-On-Screen app (Kotlin/Java/C) | `app/` | GPL-2.0-only | Fork of droidVNC-NG v2.22.3 with Android-On-Screen additions (LAN-only security core, audio streaming, URL-first UX, rebrand, manual-only startup). Derived work — same license as upstream. |
| `tools/` scripts (bash, Node, Python) | `tools/` | GPL-2.0-only | Written for this project. |
| `noVNC/app/aos-audio.js`, `noVNC/index.vnc` | vendored into assets | GPL-2.0-only | Written for this project (M5A/M4 audio player + root landing redirect). Served alongside noVNC. |
| Offline User Manual & screenshots | `doc/manual.html`, `doc/manual.pdf`, `doc/manual-assets/` | GPL-2.0-only | Written and captured for this project (PDF embeds DejaVu Sans, Bitstream Vera / Arev permissive font license; not bundled in the APK). |

## Vendored / submodule dependencies

| Component | Location | License | GPL-2.0-only compatible? |
|---|---|---|---|
| libVNCServer | `libvncserver/` (vendored in-tree, base `8c71f09`, patched) | GPL-2.0-or-later | ✅ Yes (see `libvncserver/COPYING`). Patches: `peerFilterHook` (LAN filter), multi-threaded `httpd.c` with `Content-Length` and `shutdown(SHUT_WR)` graceful teardown (fixes concurrent browser fetches and Android 7 `FIN_WAIT_1` orphan truncation), `listenerRun` HTTP select wakeup, logging, `rfbMaxClientWait`. |
| libjpeg-turbo | `libjpeg-turbo/` (submodule) | IJG **and** BSD-style zlib License + BSD-3-Clause (SIMD) | ✅ Yes — both are GPL-compatible (see `libjpeg-turbo/LICENSE.md`). Unmodified upstream. |
| noVNC | `noVNC/` (vendored in-tree, base `v1.3.0`) | **MPL-2.0** (core); some fonts SIL OFL 1.1 (see its LICENSE.txt) | ⚠️ MPL-2.0 is a *file-scope* copyleft license. noVNC files are used as served web assets with small local patches — title rebrand + one `<script>` line in `vnc.html`, title rebrand + `aos:vnc-connected`/`aos:vnc-disconnected` event dispatches in `app/ui.js` — alongside our first-party `index.vnc` and `app/aos-audio.js`. All patched files remain in source form in this repo (MPL §3.2 satisfied). We do not link noVNC into the APK's Java/Kotlin code, so no combined-work obligation arises for the app. Documented decision, 2026-12-23 (M0). |

## Third-party Gradle/Maven dependencies

| Library | Version | License | GPL-2.0-only compatible? |
|---|---|---|---|
| ZXing core (`com.google.zxing:core`) | 3.5.3 | Apache-2.0 | ✅ Yes (QR rendering, M2) |
| Kotlin stdlib / kotlinx-serialization / coroutines | 2.4.10 / 1.13.0 / 1.11.0 | Apache-2.0 | ✅ Yes |
| AndroidX (appcompat, core, preference, annotation…) | various | Apache-2.0 | ✅ Yes |
| Material Components | 1.14.0 | Apache-2.0 | ✅ Yes |
| JUnit / Espresso / AndroidX Test (test only) | various | BSD-3 / Apache-2.0 | ✅ Yes (not shipped) |

**Deliberately NOT used:** Java-WebSocket (LGPL-3.0) — incompatible with the
GPL-2.0-only choice for our static-linked Android build; the audio WebSocket
server is a small hand-rolled RFC 6455 implementation instead (M5A decision,
documented in Plan.md).

## Notice requirements

- **GPL-2.0**: full text at `COPYING`. Source for everything is in this
  repository (noVNC/libvncserver vendored in-tree; libjpeg-turbo as a submodule
  at a pinned SHA), satisfying §3.
- **Apache-2.0 deps**: notices live in the respective artifacts; Android/Google
  tooling regenerates OSS license listings at build time (Play Console
  requires the dependency list, not per-APK notice files).
- **MPL-2.0 (noVNC)**: unmodified files keep their header; the vendored tree
  includes `noVNC/LICENSE.txt` and `noVNC/AUTHORS`.
- **IJG/zlib (libjpeg-turbo)**: unmodified upstream tree with its `LICENSE.md`.
- In-app attribution: the About screen credits droidVNC-NG (Christian Beier)
  and noVNC; README.md carries full Credits & components section.

## Verdict

No license conflicts found. The shipped app is GPL-2.0-only; every dependency
is GPL-2.0-compatible or (noVNC, MPL-2.0) used in a manner that keeps its
file-scope copyleft intact with source distributed alongside.
