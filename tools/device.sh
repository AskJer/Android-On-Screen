#!/usr/bin/env bash
#
# device.sh — serial-aware adb helper for the Android-On-Screen project.
#
# Every adb invocation in this project goes through this script (or sources
# its resolver) so that multi-device setups work without code changes:
# commands target a device by SERIAL, never "the attached device".
#
# Serial resolution order:
#   1. -s/--serial flag
#   2. ANDROID_SERIAL environment variable
#   3. The only connected device (if exactly one is attached)
#   Otherwise: fail with a helpful list of connected serials.
#
# Usage:
#   tools/device.sh list                          # list connected devices + serials
#   tools/device.sh info    [-s SERIAL]           # model, Android version, SDK, ABI, IP
#   tools/device.sh shell   [-s SERIAL] CMD...    # run shell command on device
#   tools/device.sh install [-s SERIAL] APK...    # install APK(s)
#   tools/device.sh logcat   [-s SERIAL]          # stream logcat from device
#   tools/device.sh ip        [-s SERIAL]         # WiFi IP address of device
#
set -euo pipefail

die() { echo "error: $*" >&2; exit 1; }

list_serials() {
    # One "serial state" pair per line for devices in 'device' state
    adb devices | awk 'NR>1 && $2=="device" {print $1}'
}

resolve_serial() {
    local serials count
    serials=$(list_serials)
    count=$(echo "$serials" | grep -c . || true)

    if [[ -n "${SERIAL_FLAG:-}" ]]; then
        # Explicit -s flag: verify it is actually attached
        echo "$serials" | grep -qx "$SERIAL_FLAG" \
            || die "serial '$SERIAL_FLAG' is not an attached device. Attached: $(echo $serials | tr '\n' ' ' | sed 's/ $//')"
        echo "$SERIAL_FLAG"
    elif [[ -n "${ANDROID_SERIAL:-}" ]]; then
        echo "$ANDROID_SERIAL"
    elif [[ "$count" -eq 1 ]]; then
        echo "$serials"
    elif [[ "$count" -eq 0 ]]; then
        die "no Android devices attached (check USB authorization on the device)"
    else
        die "multiple devices attached — specify one with -s SERIAL or ANDROID_SERIAL:
$(adb devices | sed 's/^/    /')"
    fi
}

# --- parse global flags (-s/--serial) that may appear anywhere ---
SERIAL_FLAG=""
ARGS=()
while [[ $# -gt 0 ]]; do
    case "$1" in
        -s|--serial) [[ $# -ge 2 ]] || die "-s requires a value"; SERIAL_FLAG="$2"; shift 2 ;;
        -s*)         SERIAL_FLAG="${1#-s}"; shift ;;
        --serial=*)  SERIAL_FLAG="${1#--serial=}"; shift ;;
        *)           ARGS+=("$1"); shift ;;
    esac
done
set -- "${ARGS[@]}"

CMD="${1:-help}"; [[ $# -gt 0 ]] && shift

case "$CMD" in
    list)
        if ! adb devices | awk 'NR>1' | grep -q .; then
            echo "no devices attached"
        else
            adb devices -l
        fi
        ;;
    info)
        S=$(resolve_serial)
        echo "serial:  $S"
        out=$(adb -s "$S" shell "getprop ro.product.manufacturer; getprop ro.product.model; getprop ro.build.version.release; getprop ro.build.version.sdk; getprop ro.product.cpu.abi")
        mapfile -t lines <<< "$out"
        echo "brand:   ${lines[0]:-?}"
        echo "model:   ${lines[1]:-?}"
        echo "android: ${lines[2]:-?} (SDK ${lines[3]:-?})"
        echo "abi:     ${lines[4]:-?}"
        ;;
    ip)
        S=$(resolve_serial)
        adb -s "$S" shell "ip -f inet addr show wlan0" 2>/dev/null \
            | grep -oE 'inet [0-9.]+' | awk '{print $2}' \
            || die "could not determine wlan0 IP"
        ;;
    shell)
        S=$(resolve_serial)
        [[ $# -ge 1 ]] || die "shell requires a command"
        adb -s "$S" shell "$@"
        ;;
    install)
        S=$(resolve_serial)
        [[ $# -ge 1 ]] || die "install requires at least one APK path"
        adb -s "$S" install -r "$@"
        ;;
    logcat)
        S=$(resolve_serial)
        adb -s "$S" logcat "$@"
        ;;
    help|*)
        sed -n '2,25p' "$0" | sed 's/^# \{0,1\}//'
        exit 1
        ;;
esac