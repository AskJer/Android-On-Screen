# Remote Control via the Intent Interface

The Intent Interface allows controlling the Android-On-Screen server from other packages on the same device.

> **Security invariants enforced by `MainService`:**
> - **LAN-only WiFi binding:** `MainService` always resolves and binds to the active WiFi interface (`TRANSPORT_WIFI`) with a fail-closed same-subnet peer filter, overriding any interface passed via `EXTRA_INTERFACE`.
> - **Mandatory password:** `ACTION_START` refuses to start unless a non-empty password is set (either in saved preferences or via `EXTRA_PASSWORD`).
> - **Valid port range:** `EXTRA_PORT` must be within `1100–65534` (so derived HTTP `port - 100` and Audio WebSocket `port + 1` stay valid TCP ports).
> - **No WAN outbound connections:** `ACTION_CONNECT_REVERSE` and `ACTION_CONNECT_REPEATER` are disabled and refused.
> - **No boot-time auto-start:** `MainService` uses `START_NOT_STICKY` and has no boot receiver; on Android 10+, foreground-launching the app first may be required if runtime consent dialogs are needed.

## Use Cases
- Automation apps like [MacroDroid](https://www.macrodroid.com/), [Automate](https://llamalab.com/automate/), or [Tasker](https://tasker.joaoapps.com/)
- Controlling Android-On-Screen from code in another app or local test tooling

## Specification

Send an explicit Intent to `com.androidonscreen.app.MainService` with one of the following Actions and associated Extras set:

* `com.androidonscreen.app.ACTION_START`: Starts the server.
  * `com.androidonscreen.app.EXTRA_ACCESS_KEY`: Required String Extra containing the Intent API access key shown in Settings.
  * `com.androidonscreen.app.EXTRA_REQUEST_ID`: Optional String Extra containing a unique ID for this request, echoed back in the answer broadcast.
  * `com.androidonscreen.app.EXTRA_INTERFACE`: Accepted for compatibility, but overridden at the service chokepoint with the active WiFi interface (`TRANSPORT_WIFI`) to enforce LAN-only operation.
  * `com.androidonscreen.app.EXTRA_PORT`: Optional Integer Extra setting the listening VNC port (`1100–65534`, default `5900`). Browser HTTP uses `port - 100` (`5800`), Audio WebSocket uses `port + 1` (`5901`). Out-of-range values (including `-1`) are refused.
  * `com.androidonscreen.app.EXTRA_PASSWORD`: String Extra containing the VNC and Audio WebSocket password (required unless a password is already saved in preferences).
  * `com.androidonscreen.app.EXTRA_SCALING`: Optional Float Extra between `0.0` and `1.0` describing server-side framebuffer scaling.
  * `com.androidonscreen.app.EXTRA_VIEW_ONLY`: Optional Boolean Extra toggling view-only mode.
  * `com.androidonscreen.app.EXTRA_SHOW_POINTERS`: Optional Boolean Extra toggling per-client mouse pointers.
  * `com.androidonscreen.app.EXTRA_FILE_TRANSFER`: Optional Boolean Extra toggling file transfer (Android 12 and earlier only).
  * `com.androidonscreen.app.EXTRA_FALLBACK_SCREEN_CAPTURE`: Optional Boolean Extra indicating whether to start with fallback screen capture (slower; requires View Only off; Android 11+ only).

* `com.androidonscreen.app.ACTION_GET_CLIENTS`: Returns currently connected clients and recent connection activity.
  * `com.androidonscreen.app.EXTRA_ACCESS_KEY`: Required String Extra.
  * `com.androidonscreen.app.EXTRA_REQUEST_ID`: Optional String Extra.
  * `com.androidonscreen.app.EXTRA_RECEIVER`: Required String Extra containing the package name to receive the answer broadcast.

* `com.androidonscreen.app.ACTION_DISCONNECT`: Disconnects a specific client.
  * `com.androidonscreen.app.EXTRA_ACCESS_KEY`: Required String Extra.
  * `com.androidonscreen.app.EXTRA_REQUEST_ID`: Optional String Extra.
  * `com.androidonscreen.app.EXTRA_CLIENT_CONNECTION_ID`: Long Extra containing the `connectionId` of the client to disconnect.

* `com.androidonscreen.app.ACTION_STOP`: Stops the server.
  * `com.androidonscreen.app.EXTRA_ACCESS_KEY`: Required String Extra.
  * `com.androidonscreen.app.EXTRA_REQUEST_ID`: Optional String Extra.

* `com.androidonscreen.app.ACTION_CONNECT_REVERSE` / `com.androidonscreen.app.ACTION_CONNECT_REPEATER`: **Disabled.** Outbound WAN connections are intentionally blocked by Android-On-Screen's LAN-only policy. Sending either action returns an answer broadcast with `EXTRA_REQUEST_SUCCESS = false` and `EXTRA_ERROR_REASON`.

### Answer Broadcasts

The service answers with a Broadcast Intent whose Action mirrors your request:

* Action: the Action you requested
  * `com.androidonscreen.app.EXTRA_REQUEST_ID`: The request ID this answer corresponds to.
  * `com.androidonscreen.app.EXTRA_REQUEST_SUCCESS`: Boolean Extra describing the outcome.
  * `com.androidonscreen.app.EXTRA_ERROR_REASON`: Optional String Extra populated on failure with a human-readable refusal reason (e.g., missing password, invalid port, no active WiFi, or disabled WAN action).
  * `com.androidonscreen.app.EXTRA_CLIENTS`: For `ACTION_GET_CLIENTS`, a String Extra containing a JSON array of connected clients:
    ```json
    [
       {
         "connectionId": 123454321,
         "host": "192.168.1.2"
       }
    ]
    ```
  * `com.androidonscreen.app.EXTRA_EVENTS`: For `ACTION_GET_CLIENTS`, a String Extra containing a JSON array of recent connection-activity events (connects, disconnects, and LAN-blocked peers, newest first, up to 50 entries).

When stopped by the system, the service sends a Broadcast Intent with action `com.androidonscreen.app.ACTION_STOP` and no extras.

## Examples

### Start a password-protected view-only server on port 5901

Using `adb shell am` syntax (use `am startservice` on Android 7):

```shell
adb shell am start-foreground-service \
 -n com.androidonscreen.app/.MainService \
 -a com.androidonscreen.app.ACTION_START \
 --es com.androidonscreen.app.EXTRA_ACCESS_KEY de32550a6efb43f8a5d145e6c07b2cde \
 --es com.androidonscreen.app.EXTRA_REQUEST_ID abc123 \
 --ei com.androidonscreen.app.EXTRA_PORT 5901 \
 --es com.androidonscreen.app.EXTRA_PASSWORD supersecure \
 --ez com.androidonscreen.app.EXTRA_VIEW_ONLY true
```

### Start a server with defaults from Tasker

- Tasker action category: **System → Send Intent**
  - Action: `com.androidonscreen.app.ACTION_START`
  - Extra: `com.androidonscreen.app.EXTRA_ACCESS_KEY:<your access key from Android-On-Screen Settings>`
  - Package: `com.androidonscreen.app`
  - Class: `com.androidonscreen.app.MainService`
  - Target: Service

### Start a server with defaults from a Kotlin app

For apps targeting API level 30+, declare package visibility under `<manifest>` in `AndroidManifest.xml`:

```xml
<queries>
    <package android:name="com.androidonscreen.app" />
</queries>
```

Then send the intent:

```kotlin
val intent = Intent()
intent.component = ComponentName("com.androidonscreen.app", "com.androidonscreen.app.MainService")
intent.action = "com.androidonscreen.app.ACTION_START"
intent.putExtra("com.androidonscreen.app.EXTRA_ACCESS_KEY", "<your access key from Settings>")
startForegroundService(intent)
```

See also [MainActivity.java](../app/src/main/java/com/androidonscreen/app/ui/MainActivity.java).

### Stop the server

```shell
adb shell am start-foreground-service \
 -n com.androidonscreen.app/.MainService \
 -a com.androidonscreen.app.ACTION_STOP \
 --es com.androidonscreen.app.EXTRA_ACCESS_KEY de32550a6efb43f8a5d145e6c07b2cde \
 --es com.androidonscreen.app.EXTRA_REQUEST_ID def456
```
