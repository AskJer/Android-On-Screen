#!/usr/bin/env bash
#
# beeper.sh — owner-attention signal, played locally on the host.
#
# Protocol (agreed with owner 2026-12-24): when the agent needs the owner, it
# plays tools/assets/beep.wav through the host's sound card. In "loop" mode
# this repeats once per minute until stopped. The owner stops the loop by
# replying in chat (agent then runs `stop`).
#
# NOTE: this used to route the beep through the Android app (aos_beep extra);
# that was removed at the owner's request — the app no longer contains any
# beep code, and this script plays the WAV directly on the host instead.
#
# Usage:
#   tools/beeper.sh beep                     # single beep (mechanism test)
#   tools/beeper.sh loop  [interval_sec=60]  # background loop
#   tools/beeper.sh stop                     # stop any running loop
#   tools/beeper.sh status                   # loop running?
#
set -euo pipefail

PROJ_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PID_FILE="$PROJ_DIR/logs/beeper.pid"
BEEP_WAV="$PROJ_DIR/tools/assets/beep.wav"

play_beep() {
    if [[ ! -f "$BEEP_WAV" ]]; then
        echo "error: $BEEP_WAV not found" >&2
        return 1
    fi
    # prefer pulse/pipewire, fall back to ALSA/ffmpeg; -q/-v 0 keeps stdout clean
    if command -v paplay >/dev/null 2>&1; then
        paplay "$BEEP_WAV" >/dev/null 2>&1 || true
    elif command -v pw-play >/dev/null 2>&1; then
        pw-play --volume 1.0 "$BEEP_WAV" >/dev/null 2>&1 || true
    elif command -v ffplay >/dev/null 2>&1; then
        ffplay -nodisp -autoexit -loglevel quiet "$BEEP_WAV" >/dev/null 2>&1 || true
    elif command -v aplay >/dev/null 2>&1; then
        aplay -q "$BEEP_WAV" >/dev/null 2>&1 || true
    else
        echo "error: no audio player found (paplay/pw-play/ffplay/aplay)" >&2
        return 1
    fi
    echo "[$(date '+%H:%M:%S')] beep played (host)" >&2
}

cmd="${1:-help}"; [[ $# -gt 0 ]] && shift

case "$cmd" in
    beep)
        play_beep
        ;;
    loop)
        interval="${1:-60}"
        if [[ -f "$PID_FILE" ]] && kill -0 "$(cat "$PID_FILE")" 2>/dev/null; then
            echo "loop already running (pid $(cat "$PID_FILE"))"; exit 0
        fi
        mkdir -p "$PROJ_DIR/logs"
        setsid nohup bash -c "while true; do '$PROJ_DIR/tools/beeper.sh' beep; sleep '$interval'; done" \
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
        sed -n '2,20p' "$0" | sed 's/^# \{0,1\}//'; exit 1 ;;
esac