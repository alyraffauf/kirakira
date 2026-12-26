#!/usr/bin/env bash
# Start on a game grid, with KiraKira in the foreground. Does not launch a title.
set -euo pipefail
cd "$(dirname "$0")"
moves=${1-12}
pause=${2-0.16}
if [[ $# -gt 2 || ! $moves =~ ^[1-9][0-9]*$ || ! $pause =~ ^([0-9]+(\.[0-9]+)?|\.[0-9]+)$ ]]; then
  echo "Usage: ./bench.sh [positive-moves [pause-seconds]]" >&2
  exit 2
fi
: "${ANDROID_SERIAL:?Select a handheld using ANDROID_SERIAL}"
display_id=${DISPLAY_ID:-0}
case "$display_id" in ''|*[!0-9]*) echo "Invalid DISPLAY_ID: $display_id" >&2; exit 2;; esac
adb shell dumpsys activity activities | grep 'topResumedActivity.*town.aly.kirakira/.Home' >/dev/null ||
  { echo "Open KiraKira first" >&2; exit 1; }
mkdir -p build
folder=$(mktemp -d build/browse.XXXXXX)
trap 'rm -rf "$folder"' EXIT
# Home and its presentation are regular Android windows. The artwork and
# controls are drawn together, so measure each window independently.
refresh_hz=$(adb shell dumpsys display | awk -v id="$display_id" '
  { sub(/\r$/, "") }
  /mDisplayId=/ { in_display = ($0 ~ "mDisplayId=" id "([^0-9]|$)") }
  !found && in_display && match($0, /(renderFrameRate |fps[= ])[0-9]+(\.[0-9]+)?/) {
    rate = substr($0, RSTART, RLENGTH)
    sub(/^[^0-9]*/, "", rate)
    if (rate+0 >= 10 && rate+0 <= 1000) { printf "%.2f\n", rate+0; found=1 }
  }')
refresh_hz=${refresh_hz:-60}
adb shell "dumpsys gfxinfo town.aly.kirakira reset >/dev/null
for i in \$(seq 1 $moves); do input -d $display_id keyevent 22; sleep $pause; done
sleep .65
dumpsys gfxinfo town.aly.kirakira framestats" > "$folder/frames.txt"
trap - EXIT
echo "Moves $moves, input delay $pause s, display $display_id (${refresh_hz} Hz), capture $folder"
awk '/^Total frames rendered:|^Janky frames:|^95th percentile:/ {print} /^99th percentile:/ {exit}' "$folder/frames.txt"
# Frame timestamps are a rolling buffer. Ignore stale presentation times
# that precede the frame's vsync. Virtual displays may only report completion.
awk -F, -v refresh_hz="$refresh_hz" '
    function record(key, now,   dt) {
        if (last[key] && now > last[key]) {
            dt = now - last[key]
            elapsed[key] += dt
            intervals[key]++
            if (dt > 25000000) gaps[key]++
            if (dt > drop_ns) drops[key]++
        }
        if (now > last[key]) last[key] = now
    }
    BEGIN { drop_ns = 1.5e9 / refresh_hz }
    /^Window: / {
        window++
        label[window] = substr($0, 9)
        sub(/[[:space:]]+$/, "", label[window])
        if (!label[window]) label[window] = "Presentation"
    }
    /^Flags,/ {
        present = 0; intended = 0; completed = 0
        for (field = 1; field <= NF; field++) {
            if ($field == "DisplayPresentTime") present = field
            if ($field == "IntendedVsync") intended = field
            if ($field == "FrameCompleted") completed = field
        }
    }
    /^0,/ && window && intended {
        if (present && $present > $intended && $present < 9e18)
            record(window ":presented", $present+0)
        if (completed && $completed > $intended && $completed < 9e18)
            record(window ":completed", $completed+0)
    }
    END {
        for (i = 1; i <= window; i++) {
            metric = intervals[i ":presented"] ? "presented" : "completed"
            key = i ":" metric
            if (!intervals[key]) continue
            printf "%s (%s) %.2f FPS over %d intervals, %d over %.2f ms",
                label[i], metric, 1e9*intervals[key]/elapsed[key], intervals[key],
                drops[key]+0, drop_ns / 1e6
            if (drop_ns != 25000000) printf ", %d over 25 ms", gaps[key]+0
            printf "\n"
            found = 1
        }
        if (!found) {
            print "No launcher frame timestamps available" > "/dev/stderr"
            exit 1
        }
    }' "$folder/frames.txt"
