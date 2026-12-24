#!/usr/bin/env bash
#
# beeper.sh — owner-attention signal via the Android app as sound player.
#
# Protocol (agreed with owner 2026-12-23): when the agent needs the owner, it
# launches the app with the aos_beep extra (app plays res/raw/beep.wav), then
# force-stops it. In "loop" mode this repeats once per minute until stopped.
# The owner stops the loop by replying in chat (agent then runs `stop`).
#
# Usage:
#   tools/beeper.sh beep  [SERIAL]   # single beep (mechanism test)
#   tools/beeper.sh loop  [SERIAL] [interval_sec=60]   # background loop
#   tools/beeper.sh stop             # stop any running loop
#   tools/beeper.sh status           # loop running?
#
set -euo pipefail

PROJ_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PID_FILE="$PROJ_DIR/logs/beeper.pid"
PKG="com.androidonscreen.app"
ACT="$PKG/.MainActivity"

resolve_serial() {
    local serials count
    serials=$(adb devices | awk 'NR>1 && $2=="device" {print $1}')
    count=$(echo "$serials" | grep -c . || true)
    if [[ -n "${1:-}" ]]; then echo "$1"; return; fi
    [[ "$count" -eq 1 ]] && { echo "$serials"; return; }
    [[ "$count" -eq 0 ]] && { echo "error: no device attached" >&2; exit 1; }
    echo "error: multiple devices — pass SERIAL" >&2; exit 1
}

one_beep() {
    local s; s=$(resolve_serial "${1:-}")
    adb -s "$s" shell "am start -n $ACT --ez aos_beep true" >/dev/null 2>&1 || true
    sleep 2
    adb -s "$s" shell "am force-stop $PKG" >/dev/null 2>&1 || true
    echo "[$(date '+%H:%M:%S')] beep sent to $s" >&2
}

cmd="${1:-help}"; [[ $# -gt 0 ]] && shift

case "$cmd" in
    beep)
        one_beep "${1:-}"
        ;;
    loop)
        s="${1:-}"; interval="${2:-60}"
        if [[ -f "$PID_FILE" ]] && kill -0 "$(cat "$PID_FILE")" 2>/dev/null; then
            echo "loop already running (pid $(cat "$PID_FILE"))"; exit 0
        fi
        setsid nohup bash -c "while true; do '$PROJ_DIR/tools/beeper.sh' beep $s; sleep '$interval'; done" \
            >/dev/null 2>&1 &
        echo $! > "$PID_FILE"
        echo "beep loop started (pid $(cat "$PID_FILE"), every ${interval}s) — stop with: tools/beeper.sh stop"
        ;;
    stop)
        if [[ -f "$PID_FILE" ]]; then
            pkill -P "$(cat "$PID_FILE")" 2>/dev/null || true
            kill "$(cat "$PID_FILE")" 2>/dev/null || true
            rm -f "$PID_FILE"
            echo "beep loop stopped"
        else
            echo "no loop running"
        fi
        ;;
    status)
        if [[ -f "$PID_FILE" ]] && kill -0 "$(cat "$PID_FILE")" 2>/dev/null; then
            echo "RUNNING pid=$(cat "$PID_FILE")"
        else
            echo "not running"
        fi
        ;;
    *)
        sed -n '2,17p' "$0" | sed 's/^# \{0,1\}//'; exit 1 ;;
esac