#!/bin/sh
# NextUI starts this from Tools/<platform>/KiraKira.pak with its own
# SDCARD_PATH, PLATFORM, USERDATA_PATH and LOGS_PATH in the environment.
cd "$(dirname "$0")" || exit 1
logs=${LOGS_PATH:-/tmp}
mkdir -p "$logs"
exec ./kirakira > "$logs/KiraKira.txt" 2>&1
