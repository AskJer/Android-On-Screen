# Google Play Store Release Guide — Android-On-Screen

This guide covers every technical, asset, signing, website, and Google Play Console policy step needed to publish **`com.androidonscreen.app`** (`Android-On-Screen` v1.0.0) on Google Play.

---

## 1. Release Identity & Locked Metadata

| Field | Value |
|---|---|
| **App Name** | `Android-On-Screen` |
| **Package Name (`applicationId`)** | `com.androidonscreen.app` (permanent; verified on Android Developer Console) |
| **Version** | `versionName "1.0.0"`, `versionCode 68` (`app/build.gradle`) |
| **SDK Targets** | `minSdk 24` (Android 7.0), `targetSdk 36`, `compileSdk 37` |
| **ABIs & 16 KB Alignment** | `arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64` — ELF segments verified `0x4000` (16 KB aligned) |
| **Native Debug Symbols** | `debugSymbolLevel = 'FULL'` (embedded automatically in `.aab`) |
| **Form Factors** | Phones, Tablets, and **Android TV** (`LEANBACK_LAUNCHER` + `mipmap-xhdpi/banner.png`) |
| **Website & Self-Hosted APK** | `https://androidonscreen.com` (`https://androidonscreen.com/download/`) |
| **Companion Web Subdomain** | `https://app.androidonscreen.com` (`/manual/`, `/support/`) |
| **User Manual (offline & online)** | `./doc/manual.html` & `./doc/manual.pdf` (`https://app.androidonscreen.com/manual/`) |
| **Privacy Policy URL** | `https://androidonscreen.com/privacy/` |
| **Support Email** | `support@androidonscreen.com` |
| **Developer Account** | `askjerdevelopment@gmail.com` |
| **Source & License** | `https://github.com/AskJer/Android-On-Screen` (`GPL-2.0-only`) |

---

## 2. Pre-Submission Website Checklist (Complete — Live over HTTPS)

Google Play reviewers and automated policy checks fetch your Privacy Policy URL and verify your website/domain. All four items are published and verified over HTTPS on DreamHost:

1. [x] **`https://androidonscreen.com`** — Live landing page + self-hosted signed APK download page (`/download/`, serving `Android-On-Screen-1.0.0.apk` and `.sha256`), linking to the Privacy Policy, GitHub source (GPL-2.0-only), and `support@androidonscreen.com`.
2. [x] **`https://androidonscreen.com/privacy/`** — Serves [`PRIVACY.md`](../PRIVACY.md) over HTTPS (HTTP 200, no login wall, mobile-readable). Tapping **Privacy Policy** inside the app opens this page cleanly.
3. [x] **`https://app.androidonscreen.com`** — Live companion hub hosting the illustrated User Manual (`/manual/` + downloadable `/manual/manual.pdf`, mirrored in `./doc/manual.html` and `./doc/manual.pdf`) and Support Center (`/support/`).
4. [x] **`support@androidonscreen.com`** — Created and active for Play Console and user-support correspondence.

---

## 3. Upload Keystore & Signed Release Bundle (`.aab`) — Configured & Built

Google Play requires **Android App Bundle (`.aab`)** format signed with an upload key (Google manages the final distribution signing key via **Play App Signing**). The RSA-4096 PKCS12 upload keystore and local gitignored `keystore.properties` are configured, signed `app-release.aab` and `app-release.apk` have been built and verified, and `com.androidonscreen.app` + its SHA-256 certificate fingerprint are **Verified** on the Android Developer Console. Keep the reference commands below for future releases.

> **Keep your keystore and passwords outside the git repository** (e.g. `~/android-keys/`) and back them up in at least two secure locations (password manager + encrypted backup). Never commit `keystore.properties`, `*.jks`, or `*.keystore` (already listed in `.gitignore`).

### Step 3.1 — Create the upload keystore (one-time)

```bash
mkdir -p ~/android-keys && chmod 700 ~/android-keys
keytool -genkeypair -v \
  -keystore ~/android-keys/androidonscreen-upload.jks \
  -storetype PKCS12 \
  -alias aos-upload \
  -keyalg RSA \
  -keysize 4096 \
  -validity 10000 \
  -dname "CN=Android-On-Screen, O=Android-On-Screen, L=City, ST=State, C=US"
```

### Step 3.2 — Create local `keystore.properties` at repo root (gitignored)

```properties
storeFile=/home/jer/android-keys/androidonscreen-upload.jks
storePassword=<YOUR_STORE_PASSWORD>
keyAlias=aos-upload
keyPassword=<YOUR_KEY_PASSWORD>
```

`app/build.gradle` detects `../keystore.properties` automatically and signs release artifacts.

### Step 3.3 — Build and verify the signed `.aab`

```bash
./gradlew clean testDebugUnitTest bundleRelease
```

Artifacts produced:
- **App Bundle to upload:** `app/build/outputs/bundle/release/app-release.aab`
- **R8/ProGuard deobfuscation mapping (upload to Play Console → App bundle explorer if not auto-bundled):** `app/build/outputs/mapping/release/mapping.txt`
- **Verify signature:**
  ```bash
  jarsigner -verify -verbose -certs app/build/outputs/bundle/release/app-release.aab
  ```
- **Optional local install test from `.aab`** using Google's `bundletool`:
  ```bash
  bundletool build-apks --bundle=app/build/outputs/bundle/release/app-release.aab \
    --output=logs/aos.apks --ks=~/android-keys/androidonscreen-upload.jks --ks-key-alias=aos-upload
  bundletool install-apks --apks=logs/aos.apks
  ```

---

## 4. Store Listing & Graphics Assets

All store listing text and graphics are stored under `fastlane/metadata/android/en-US/`:

| Play Console Field | File / Value | Spec Check |
|---|---|---|
| **App Name** | `Android-On-Screen` | 17 / 30 chars |
| **Short Description** | `fastlane/metadata/android/en-US/short_description.txt` | 71 / 80 chars |
| **Full Description** | `fastlane/metadata/android/en-US/full_description.txt` | ~1,800 / 4,000 chars |
| **App Icon** | `fastlane/metadata/android/en-US/images/icon.png` | **512 × 512** PNG, opaque |
| **Feature Graphic** | `fastlane/metadata/android/en-US/images/featureGraphic.png` | **1024 × 500** PNG, opaque |
| **Phone Screenshots** | `fastlane/metadata/android/en-US/images/phoneScreenshots/*.png` | ≥ 2 live screenshots |
| **Android TV Banner** | `fastlane/metadata/android/en-US/images/tvBanner.png` | **1280 × 720** PNG (in-APK `mipmap-xhdpi/banner.png` is 320 × 180) |
| **App Category** | **Tools** | — |
| **Tags (up to 5)** | Tools, Productivity, Utilities | — |
| **Email Address** | `support@androidonscreen.com` | — |
| **Website** | `https://androidonscreen.com` | — |
| **Privacy Policy** | `https://androidonscreen.com/privacy/` | — |

> **Android TV note:** Because `AndroidManifest.xml` includes `LEANBACK_LAUNCHER` and `mipmap-xhdpi/banner.png` (320×180), the APK works on Android TV out of the box. In Play Console → **Release → Setup → Advanced settings → Form factors**, if you opt into **Android TV**, Play Console will also ask for at least 1 Android TV screenshot (1280×720 or 1920×1080 landscape, e.g., captured from an Android TV emulator or TV device) alongside `tvBanner.png`. You can opt into Android TV at v1.0 launch once you have a TV screenshot, or leave the TV Play Store track unchecked until you capture one (sideloaded TV installs still display the new banner immediately).

---

## 5. Google Play Console Declarations (Copy-Paste Ready)

### 5.1 App Content — Privacy Policy, Ads, Content Rating, Target Audience

- **Privacy Policy:** `https://androidonscreen.com/privacy/`
- **Ads:** **No**, my app does not contain ads.
- **App Access:** All functionality is available without special login credentials (the user sets their own local VNC password on-device — explain in App Access notes: *"No account or cloud login is required. To test the app, connect the device to WiFi, enter any password in Settings (e.g., `test1234`), grant Screen Capture and optional Accessibility permissions, press Start, and open the displayed `http://<device-ip>:5800/` URL in a browser on the same WiFi network."*).
- **Content Rating (IARC):** Utility / Tools → No violence, sexual content, profanity, controlled substances, user-to-user public chat, or location sharing → Expected **Everyone / PEGI 3**.
- **Target Audience:** **13+ / 16+ / 18+** (General utility; not designed specifically for children).
- **News / COVID / Financial / Health / Government:** **No** to all.

### 5.2 Data Safety Form

- **Does your app collect or share any of the required user data types?** → **No**
- **Reason:** All screen frames, input events, clipboard text, and playback audio stay strictly on the user's local WiFi network (LAN) and are never sent off the user's LAN or to any developer/third-party server. Zero analytics, telemetry, crash SDKs, or ad SDKs are bundled.

### 5.3 AccessibilityService Declaration (CRITICAL — Highest Review Risk)

Google Play strictly reviews apps declaring `BIND_ACCESSIBILITY_SERVICE`.

1. **Is your app an accessibility tool (`isAccessibilityTool`)?** → **No** (verified: `android:isAccessibilityTool` is NOT set in `app/src/main/res/xml*/input_service_config.xml`).
2. **Core functionality justification (copy-paste into Play Console):**
   > Android-On-Screen is an open-source, LAN-only remote control application that allows a user to view and control their own Android device from a web browser on the same local WiFi network. The core remote-control feature requires Android's `AccessibilityService` API (`InputService`) solely to inject user-initiated remote touch, mouse, scroll, keyboard, and navigation shortcut events (Home, Back, Recents, Power, Volume) from an authenticated local browser session without requiring root access or USB debugging. Before sending the user to Android Accessibility Settings, the app displays a prominent in-app disclosure (`InputRequestActivity`) explaining what the service does, confirming that no personal data, keystrokes, or screen content are ever collected, logged, stored, or transmitted to any external server, and offering explicit **Continue** and **Decline** buttons (declining still allows View-Only screen viewing). The service performs no background scraping, no automated clicking, no ad interaction, and no off-device data transmission.
3. **Prominent Disclosure & Demo Video (Unlisted YouTube URL required):**
   Record a clean 45–60 second screen recording on a real Android phone showing every step continuously:
   - **0:00–0:10:** Launch **Android-On-Screen**, enter a password in Settings, tap **Start**.
   - **0:10–0:25:** Pause clearly on the **Accessibility Service Disclosure** dialog (`InputRequestActivity`) so the reviewer can read the full disclosure text and the **Continue** / **Decline** buttons.
   - **0:25–0:38:** Tap **Continue** → Android Accessibility Settings opens → enable **Android-On-Screen** → return to the app and accept the Screen Capture prompt.
   - **0:38–0:55:** Show the Connect Card (`http://192.168.x.x:5800/` + QR code), open that URL in a browser on the same WiFi network, enter the password, and demonstrate clicking/tapping/typing on the phone screen remotely from the browser.
   - Upload to YouTube as **Unlisted** (not Private!) and paste the URL into the Play Console Accessibility declaration.

### 5.4 Foreground Service (FGS) Declarations

`AndroidManifest.xml` declares two foreground service types. Play Console requires a justification + short video (you can reuse the same unlisted YouTube video if it shows both the active notification and screen streaming):

1. **`FOREGROUND_SERVICE_MEDIA_PROJECTION` (`MediaProjectionService`):**
   - **Use case:** User-initiated live screen streaming (and Android 10+ `AudioPlaybackCapture` media playback audio streaming) to the user's own web browser over the local WiFi network.
   - **User control & visibility:** Starts only after the user explicitly presses **Start** and accepts Android's system MediaProjection consent dialog; displays a persistent ongoing notification while active and stops immediately when the user presses **Stop**.
2. **`FOREGROUND_SERVICE_CONNECTED_DEVICE` (`MainService`):**
   - **Use case:** Hosts the local WiFi HTTP/noVNC, VNC, and audio WebSocket servers that maintain active peer-to-peer LAN connections with the user's browser on another local device (PC, laptop, tablet, or TV).
   - **User control & visibility:** Runs only while the user has explicitly started the local server, shows connected-client status in a persistent notification, binds exclusively to the local WiFi interface with same-subnet filtering, and stops immediately when the user taps **Stop**.

### 5.5 `RECORD_AUDIO` Note (If Questioned in Review Notes)

Include a short reviewer note in Play Console release notes / App Access:
> `RECORD_AUDIO` is requested at runtime on Android 10+ solely because Android requires it as a system prerequisite for `AudioPlaybackCapture` (capturing the device's own media output mix during a MediaProjection session). The app never opens or records the physical microphone.

---

## 6. Closed Testing & Production Rollout

- **Personal Play Console accounts created after November 13, 2023:** Google Play requires a **Closed Testing** track with at least **12 testers opted in continuously for 14 consecutive days** before Production access can be requested.
  1. Upload signed `app-release.aab` to **Testing → Closed testing**.
  2. Recruit ≥ 12 real Android testers (aim for 15–20 for buffer in case someone uninstalls/opts out), share the opt-in link, and have them install and exercise the app across the 14 days.
  3. After 14 continuous days, click **Apply for production** in Play Console and submit the Production release.
- **Organization Play Console accounts (with D-U-N-S number):** Exempt from the 12-tester / 14-day gate — can submit directly to Production after internal testing.

---

## 7. Pre-Upload Verification Checklist

Current release status before uploading `app-release.aab` to Play Console:

- [x] `https://androidonscreen.com` (`/`, `/download/`, `/privacy/`) and `https://app.androidonscreen.com` (`/`, `/manual/`, `/manual/manual.pdf`, `/support/`) are live and verified over HTTPS.
- [x] `support@androidonscreen.com` is created.
- [x] `./gradlew testDebugUnitTest` passes (74/74 JVM unit tests green).
- [x] `node tools/test-client/audio-ui-test.js` passes (36/36 green).
- [x] `./gradlew bundleRelease` succeeds with `keystore.properties`, signed `app-release.aab` & `app-release.apk` verified, and `com.androidonscreen.app` + SHA-256 certificate fingerprint `Verified` on Android Developer Console.
- [ ] Google Play Console ID verification complete for `askjerdevelopment@gmail.com`.
- [ ] Final cross-browser acceptance pass + latest no-boot release build spot-checked on at least one Android 10+ device (screen + input + audio + Privacy Policy link + Accessibility disclosure dialog) and one Android 7–9 device (screen + input + audio controls hidden).
- [ ] Unlisted YouTube Accessibility/FGS demo video recorded, uploaded, and verified playable in an incognito browser window.
- [ ] Keystore (`*.jks`) and passwords confirmed backed up in two secure locations outside the repository.
- [ ] Signed `app-release.aab` uploaded to Play Console Closed Testing (12+ testers for 14 consecutive days) and Production release submitted.
