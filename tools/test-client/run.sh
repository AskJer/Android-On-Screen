#!/usr/bin/env bash
# AOS Node test client wrapper — resolves device serial + WiFi IP automatically
# (multi-device ready: pass a serial as $1, or set AOS_SERIAL).
#
# Usage:
#   tools/test-client/run.sh                 # auto-detect single device
#   tools/test-client/run.sh ZA223F9B62      # explicit serial
#   AOS_PASSWORD=... tools/test-client/run.sh
#
# Env: AOS_SERIAL, AOS_PASSWORD (default: aos-test-123), AOS_PORT (5900),
#      AOS_HTTP_PORT (port-100), AOS_MIRROR=1 to inject client logs into device logcat.
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
DEV="$ROOT/tools/device.sh"

SERIAL="${1:-${AOS_SERIAL:-}}"
if [[ -z "$SERIAL" ]]; then
	# auto: only when exactly one device attached
	mapfile -t lines < <(adb devices | awk 'NR>1 && $2=="device" {print $1}')
	if [[ "${#lines[@]}" -eq 1 ]]; then
		SERIAL="${lines[0]}"
	else
		echo "ERROR: need exactly one device or pass serial explicitly (got ${#lines[@]})" >&2
		exit 2
	fi
fi

IP="$("$DEV" -s "$SERIAL" ip 2>/dev/null || "$DEV" ip)"
IP="${IP//$'\r'/}"
PORT="${AOS_PORT:-5900}"
HTTP_PORT="${AOS_HTTP_PORT:-$((PORT - 100))}"
PASSWORD="${AOS_PASSWORD:-aos-test-123}"

MIRROR_FLAG=()
[[ "${AOS_MIRROR:-0}" == "1" ]] && MIRROR_FLAG=(--mirror-to-device)

echo "AOS-RunSh: serial=$SERIAL ip=$IP port=$PORT http=$HTTP_PORT" >&2
exec node --openssl-legacy-provider "$HERE/aos-vnc-test.js" \
	--host "$IP" --port "$PORT" --http-port "$HTTP_PORT" \
	--password "$PASSWORD" --serial "$SERIAL" "${MIRROR_FLAG[@]}"