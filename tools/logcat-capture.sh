#!/usr/bin/env bash
#
# logcat-capture.sh — persistent, prefiltered logcat capture per Android device.
#
# Why: older Android devices have tiny logcat ring buffers; by the time you
# look, the evidence is gone. This script runs a background logcat stream per
# device serial, pipes it through grep (preFiltered to the tags this project
# cares about), and appends to a local file in logs/ that the agent and owner
# can consult at any time.
#
# One capture per attached serial: logs/logcat-<SERIAL>.log (+ .pid file).
#
# Tag filter (override with LOGCAT_FILTER env):
#   - AOS-*        : our project's log tags (convention: Log.d("AOS-<Component>", ...))
#   - upstream droidVNC-NG tags: MainService, MediaProjectionService, etc.
#   - libvncserver native logs
#
# Usage:
#   tools/logcat-capture.sh start [SERIAL]   # start capture (all devices, or one serial)
#   tools/logcat-capture.sh stop  [SERIAL]   # stop capture
#   tools/logcat-capture.sh status           # show running captures + file sizes
#   tools/logcat-capture.sh tail  [SERIAL]   # follow one capture file (Ctrl-C to exit)
#   tools/logcat-capture.sh clear [SERIAL]   # truncate capture files (keeps streams)
#
set -euo pipefail

PROJ_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
LOG_DIR="$PROJ_DIR/logs"
# Anchored to log TAG position in threadtime output ("... LEVEL TAG: msg") so
# substring coincidences (e.g. TransparentMainActivity) don't leak in.
FILTER="${LOGCAT_FILTER:-([[:space:]])(AOS-[A-Za-z0-9_.-]*|MainService|MediaProjectionService|MainActivity|InputService|InputRequestActivity|MPRequestActivity|OnBootReceiver|libvncserver|VncServer|droidvnc-ng \(native\))[[:space:]]*:}"

mkdir -p "$LOG_DIR"

log_file()  { echo "$LOG_DIR/logcat-$1.log"; }
pid_file()  { echo "$LOG_DIR/logcat-$1.pid"; }

attached_serials() { adb devices | awk 'NR>1 && $2=="device" {print $1}'; }

is_running() {
    local pidfile; pidfile=$(pid_file "$1")
    [[ -f "$pidfile" ]] && kill -0 "$(cat "$pidfile")" 2>/dev/null
}

cmd_start() {
    local serials=("$@")
    [[ ${#serials[@]} -eq 0 ]] && mapfile -t serials < <(attached_serials)
    [[ ${#serials[@]} -gt 0 ]] || { echo "error: no devices attached" >&2; exit 1; }

    for s in "${serials[@]}"; do
        if is_running "$s"; then
            echo "[$s] already running (pid $(cat "$(pid_file "$s")")) -> $(log_file "$s")"
            continue
        fi
        # setsid+nohup: capture survives this shell exiting. grep --line-buffered
        # so lines land in the file immediately. -T "$LOGCAT_SINCE" avoids replaying
        # the whole ring buffer on (re)start — default '1' = only new lines from now
        # on (set LOGCAT_SINCE='' to replay buffer, or a timestamp for a custom start).
        # adb logcat streams until device disconnects; a reconnecting device needs
        # a restart of this capture.
        local since_arg=()
        [[ -n "${LOGCAT_SINCE-1}" ]] && since_arg=(-T "${LOGCAT_SINCE-1}")
        setsid nohup bash -c \
            "adb -s '$s' logcat -v threadtime ${since_arg[*]:-} 2>&1 | grep --line-buffered -E '$FILTER' >> '$(log_file "$s")'" \
            >/dev/null 2>&1 &
        echo $! > "$(pid_file "$s")"
        echo "[$s] capturing -> $(log_file "$s") (pid $(cat "$(pid_file "$s")"))"
    done
}

cmd_stop() {
    local serials=("$@")
    [[ ${#serials[@]} -eq 0 ]] && mapfile -t serials < <(ls "$LOG_DIR" 2>/dev/null | sed -n 's/^logcat-\(.*\)\.pid$/\1/p')
    [[ ${#serials[@]} -gt 0 ]] || { echo "no captures to stop"; return 0; }

    for s in "${serials[@]}"; do
        local pf; pf=$(pid_file "$s")
        if [[ -f "$pf" ]]; then
            local pid; pid=$(cat "$pf")
            # kill the wrapper and any adb logcat child for this serial
            pkill -P "$pid" 2>/dev/null || true
            kill "$pid" 2>/dev/null || true
            rm -f "$pf"
            echo "[$s] stopped"
        else
            echo "[$s] not running (no pid file)"
        fi
    done
}

cmd_status() {
    local found=0
    for pf in "$LOG_DIR"/logcat-*.pid; do
        [[ -e "$pf" ]] || continue
        found=1
        local s; s=$(basename "$pf" .pid); s=${s#logcat-}
        local pid; pid=$(cat "$pf")
        local state="STOPPED"
        kill -0 "$pid" 2>/dev/null && state="RUNNING"
        local size="0B"
        [[ -f "$(log_file "$s")" ]] && size=$(du -h "$(log_file "$s")" | cut -f1)
        echo "[$s] $state pid=$pid size=$size -> $(log_file "$s")"
    done
    [[ $found -eq 0 ]] && echo "no captures defined"
    # warn about attached devices without an active capture
    while read -r s; do
        [[ -n "$s" ]] && ! is_running "$s" && echo "[$s] attached but NOT capturing — run: tools/logcat-capture.sh start $s"
    done < <(attached_serials)
    return 0
}

cmd_tail() {
    local s="${1:-}"
    [[ -n "$s" ]] || { mapfile -t attached < <(attached_serials); s="${attached[0]:-}"; }
    [[ -n "$s" ]] || { echo "error: no device specified/attached" >&2; exit 1; }
    tail -f "$(log_file "$s")"
}

cmd_clear() {
    local serials=("$@")
    [[ ${#serials[@]} -eq 0 ]] && mapfile -t serials < <(attached_serials)
    for s in "${serials[@]}"; do
        : > "$(log_file "$s")" 2>/dev/null || touch "$(log_file "$s")"
        echo "[$s] cleared $(log_file "$s")"
    done
}

CMD="${1:-help}"; [[ $# -gt 0 ]] && shift
case "$CMD" in
    start)  cmd_start "$@" ;;
    stop)   cmd_stop "$@" ;;
    status) cmd_status ;;
    tail)   cmd_tail "$@" ;;
    clear)  cmd_clear "$@" ;;
    *) sed -n '2,30p' "$0" | sed 's/^# \{0,1\}//'; exit 1 ;;
esac