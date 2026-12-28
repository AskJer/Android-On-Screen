# Preseed Preferences

Android-On-Screen can be supplied with default preferences that apply if preferences
were not yet changed by the user.

## Via JSON File
Create a file named `defaults.json` under
`<external files directory>/Android/data/com.androidonscreen.app/files/` where
`<external files directory>` is typically `/storage/emulated/0` or `/sdcard`.

An example `defaults.json` (only the entries you want to override need to be provided):

```json
{
    "port": 5900,
    "scaling": 0.7,
    "viewOnly": false,
    "showPointers": false,
    "fileTransfer": true,
    "audio": true,
    "muteLocal": true,
    "password": "supersecure",
    "accessKey": "evenmoresecure",
    "chordRecents": "Control_L+Shift_L+Escape",
    "chordHome": "Home",
    "chordBack": "Escape",
    "chordPower": "End",
    "chordVolumeUp": "Control_L+Alt_L+Page_Up",
    "chordVolumeDown": "Control_L+Alt_L+Page_Down",
    "chordRotate": "Control_L+Alt_L+Delete"
}
```

**Notes on security & retired upstream keys:**
- `port` must be between `1100` and `65534` (browser HTTP uses `port - 100`; Audio WebSocket uses `port + 1`).
- `password` is mandatory — Android-On-Screen refuses to start the server without a non-empty password.
- `audio` and `muteLocal` apply on Android 10+ (API 29+) only; they are ignored on Android 7–9.
- `interfaceName` is overridden at runtime by LAN-only WiFi enforcement (`TRANSPORT_WIFI`).
- `portReverse`, `portRepeater`, `startOnBoot`, and `startOnBootDelay` are retained in `Defaults.kt` for JSON schema compatibility only — outbound WAN connections and boot-time auto-start are disabled in Android-On-Screen.

The `chord*` values are the key combinations a VNC client can use to trigger a keyboard shortcut
action. A chord is one or more keys joined with `+`, each named after its X11 keysym with the `XK_`
prefix stripped, matched case-sensitively:

* any of the modifiers `Control_L`/`Control_R`, `Alt_L`/`Alt_R`, `Shift_L`/`Shift_R` -- either side
  matches, and they may appear in any order
* one trigger key, which can be **any** X11 key name, not only the ones the in-app picker provides.
  See [rfb/keysym.h](https://github.com/LibVNC/libvncserver/blob/master/include/rfb/keysym.h) for
  the full set.

An empty/unknown value turns that keyboard shortcut off. A chord assigned to two keyboard shortcut
actions leaves only the first working -- both are logged as warnings by InputService.

**NOTE**: a key bound to a shortcut is consumed and no longer reaches the app on the device, so avoid
binding keys that get typed.

**NOTE**: `chordRotate` only has an effect on RK3288-based devices with a portrait-in-landscape display quirk; on other hardware the setting is ignored.

## Via Managed App Restrictions
If you are using a device owner app, you can also preseed preferences via [managed app restrictions](https://developer.android.com/work/managed-configurations) (defined in `app/src/main/res/xml/app_restrictions.xml`).

**NOTE**: Updates to app restrictions are only applied when the service restarts.
