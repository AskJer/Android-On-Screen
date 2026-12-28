# Privacy Policy for Android-On-Screen

**Effective Date:** December 27, 2026  
**Application:** Android-On-Screen (`com.androidonscreen.app`)  
**Website:** https://androidonscreen.com  
**Privacy Policy URL:** https://androidonscreen.com/privacy/  
**Support Contact:** support@androidonscreen.com  
**Source Code:** https://github.com/AskJer/Android-On-Screen

---

## Summary

**Android-On-Screen does not collect, store, sell, or share any personal data.**

Android-On-Screen is an open-source (GPL-2.0-only), local-network-only remote control app. All screen video, remote input, clipboard text, and playback audio stay strictly inside your local WiFi network (LAN) between your Android device and the web browser you explicitly connect. The app operates entirely on-device with no user accounts, no cloud servers, no analytics, no telemetry, no crash-reporting SDKs, and no advertising networks.

---

## Data Collection and Sharing

- **Personal data collected:** None.
- **Data shared with third parties:** None.
- **Accounts or registration:** None required.
- **Analytics, tracking, or advertising SDKs:** None included.
- **External network connections:** Android-On-Screen binds exclusively to your local WiFi network interface and enforces a fail-closed local-subnet peer filter. It does not transmit screen content, audio, input events, IP addresses, passwords, or device identifiers to any external server.
  - The only time a web browser leaves your local network is if **you manually tap** an external link inside the app (such as **Privacy Policy**, **Provide Feedback**, the project website, or the GitHub source links).

---

## On-Device Storage

Settings you configure inside the app — such as your chosen TCP port, VNC password, Intent API access key, display scaling, keyboard shortcuts, and audio preferences — are stored locally on your Android device in standard Android `SharedPreferences`. Connection activity logs (local IP addresses of LAN devices that connected or were refused) are held only in volatile memory while the app is running and are never uploaded anywhere.

---

## Permissions Explained

Android-On-Screen requests only the Android permissions strictly necessary to perform local-network remote viewing and control:

1. **Accessibility Service (`BIND_ACCESSIBILITY_SERVICE`)**
   - **Why it is used:** Enables injecting remote touch, mouse, scroll, keyboard, and navigation shortcut events (Home, Back, Recents, Power, Volume) sent from your authenticated browser on your local WiFi network (and optional fallback screen capture when `MediaProjection` is unavailable).
   - **How data is handled:** Input events are delivered directly to the Android operating system on-device. Android-On-Screen **never collects, logs, stores, or transmits** personal information, typed passwords, keystrokes, or screen content to any external server.
   - **Your choice:** Before you are directed to Android Accessibility Settings, Android-On-Screen displays a prominent in-app disclosure with explicit **Continue** / **Decline** options. If you decline, you can still use Android-On-Screen in **View Only** mode, and you can disable the service at any time in Android Settings.

2. **Screen Capture (`MediaProjection` & `FOREGROUND_SERVICE_MEDIA_PROJECTION`)**
   - **Why it is used:** Captures your Android display in real time so it can be viewed in your local web browser. Android asks for your explicit confirmation before capture begins.
   - **How data is handled:** Video frames are encoded on-device and sent only to authenticated clients on your local WiFi subnet. Nothing is recorded to disk or sent over the internet.

3. **Device Playback Audio (`RECORD_AUDIO` & `MODIFY_AUDIO_SETTINGS`, Android 10+)**
   - **Why it is used:** Android 10 and later require the `RECORD_AUDIO` runtime permission as a technical prerequisite for Android's `AudioPlaybackCapture` API to stream the device's own media playback audio to your browser. `MODIFY_AUDIO_SETTINGS` is used solely to optionally silence the phone's speaker while audio is streaming to your browser and automatically restore the previous volume when you disconnect.
   - **Important:** Android-On-Screen **never records or accesses your physical microphone**. On Android 7–9, audio streaming is disabled and audio permissions are not requested.

4. **Local Network & Foreground Service (`INTERNET`, `ACCESS_WIFI_STATE`, `ACCESS_NETWORK_STATE`, `CHANGE_NETWORK_STATE`, `FOREGROUND_SERVICE_CONNECTED_DEVICE`, `WAKE_LOCK`, `POST_NOTIFICATIONS`)**
   - **Why it is used:** Runs the embedded local HTTP/noVNC, VNC, and audio WebSocket servers on your active WiFi interface, displays your local connection URL and QR code, enforces same-subnet peer filtering, keeps the session responsive while active, and shows a persistent notification whenever remote access is running.

5. **Optional Features (`WRITE_EXTERNAL_STORAGE` on Android 12 and below)**
   - **Why it is used:** Supports optional VNC file transfer on Android 7–12 (hidden and unused on Android 13+).
   - **No boot-time background startup:** Android-On-Screen does not request `RECEIVE_BOOT_COMPLETED` and does not start web services or access WiFi at device boot — network servers only start after you open the app and tap **Start**.

---

## Security

Every remote VNC and audio WebSocket session requires a mandatory password set by you on the device. The server refuses to start without a password and refuses connections from outside your local WiFi subnet. Because v1.0 serves plaintext HTTP/WebSocket traffic inside your LAN, use Android-On-Screen only on trusted private WiFi networks you control.

---

## Children's Privacy

Android-On-Screen is a general-purpose utility app and does not knowingly collect personal information from anyone, including children under 13 (or the equivalent minimum age in your jurisdiction), because the app collects no personal data at all.

---

## Open-Source Verification

Android-On-Screen is licensed under the GNU General Public License v2.0 (`GPL-2.0-only`). Anyone can audit the complete source code at https://github.com/AskJer/Android-On-Screen to verify every statement in this policy.

---

## Changes to This Policy

If future versions of Android-On-Screen change how data or permissions are handled, this privacy policy will be updated at https://androidonscreen.com/privacy/ with a new effective date before the updated app is released.

---

## Contact

If you have questions about this privacy policy or Android-On-Screen, please contact:

- **Email:** support@androidonscreen.com
- **Website:** https://androidonscreen.com
- **Issue Tracker:** https://github.com/AskJer/Android-On-Screen/issues
