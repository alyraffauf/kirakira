#!/usr/bin/env bash
# Run inside emulator.sh. The grid can move between panels during a test.
set -euo pipefail
: "${ANDROID_SERIAL:?}" "${KIRAKIRA_OUT:?}" "${SECONDARY_SURFACE:?}"
prefix="$KIRAKIRA_OUT/${1:-screen}"
adb exec-out screencap -p >"$prefix-primary.png"
adb exec-out screencap -p -d "$SECONDARY_SURFACE" >"$prefix-secondary.png"
echo "Captured $prefix-{primary,secondary}.png"
