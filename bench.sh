#!/usr/bin/env bash
# Start on a game grid, with KiraKira in the foreground. Does not launch a title.
set -eu
cd "$(dirname "$0")"
: "${ANDROID_SERIAL:?Select a handheld using ANDROID_SERIAL}"
moves=${1:-12}
pause=${2:-0.16}
display_id=${DISPLAY_ID:-0}
case "$moves" in ''|*[!0-9]*) exit 2;; esac
case "$pause" in ''|*[!0-9.]*) exit 2;; esac
case "$display_id" in ''|*[!0-9]*) echo "Invalid DISPLAY_ID: $display_id" >&2; exit 2;; esac
adb shell dumpsys activity activities | grep 'topResumedActivity.*town.aly.kirakira/.Home' >/dev/null ||
  { echo "Open KiraKira first" >&2; exit 1; }
mkdir -p build
folder=$(mktemp -d build/browse.XXXXXX)
# Android names the child buffer queue "bbq-wrapper". Count only the one parented
# by KiraKira's artwork layer, so separate status-bar refreshes do not inflate its count.
listing=$(adb shell dumpsys SurfaceFlinger --list)
parent=$(printf '%s\n' "$listing" | sed -n 's/.*{KiraKira artwork#\([0-9]*\) parentId=.*/\1/p')
if [ -n "$parent" ]; then
    layer=$(printf '%s\n' "$listing" | awk -v parent="$parent" '
        /{bbq-wrapper#/ { split($2,p,"="); if(p[2]+0==parent+0) {split($1,n,"{");print n[2]} }')
elif printf '%s\n' "$listing" | grep -Eq '^KiraKira artwork#[0-9]+$'; then
    # The Android 13 compositor lists the artwork surface directly.
    layer=$(printf '%s\n' "$listing" | grep -E '^KiraKira artwork#[0-9]+$')
else
    layer=$(printf '%s\n' "$listing" | grep -E 'SurfaceView\[(town.aly.kirakira[^]]*)?\]\(BLAST\)' | cut -d'{' -f2 | cut -d' ' -f1)
fi
if [ -z "$layer" ] || [ "$(printf '%s\n' "$layer" | wc -l)" -ne 1 ]; then
  echo "Could not isolate the KiraKira artwork surface" >&2
  exit 1
fi
surface_times() {
    adb shell "dumpsys SurfaceFlinger --latency '$layer'" | awk 'NF==3 && $2>0 && $2<9e18 {print $2}'
}
detect_refresh_hz() {
    local hz
    hz=$(adb shell "dumpsys SurfaceFlinger --latency '$layer'" | awk '
        NR==1 {
            sub(/\r$/, "")
            if ($1 ~ /^[0-9]+$/ && $1 >= 1000000 && $1 <= 100000000) {
                printf "%.2f\n", 1e9 / $1
            }
            exit
        }')
    if [ -z "$hz" ]; then
        hz=$(adb shell dumpsys display | awk -v id="$display_id" '
            { sub(/\r$/, "") }
            /mDisplayId=/ { in_display = ($0 ~ "mDisplayId=" id "([^0-9]|$)") }
            in_display && match($0, /(renderFrameRate |fps[= ])[0-9]+(\.[0-9]+)?/) {
                val = substr($0, RSTART, RLENGTH)
                sub(/^[^0-9]*/, "", val)
                if (val+0 >= 10 && val+0 <= 1000) { printf "%.2f\n", val+0; exit }
            }')
    fi
    printf '%s\n' "${hz:-60}"
}
refresh_hz=$(detect_refresh_hz)
surface_times > "$folder/before.txt"
adb shell "dumpsys gfxinfo town.aly.kirakira reset >/dev/null
for i in \$(seq 1 $moves); do input -d $display_id keyevent 22; sleep $pause; done
sleep .65
dumpsys gfxinfo town.aly.kirakira framestats" > "$folder/frames.txt"
surface_times > "$folder/after.txt"
echo "Moves $moves, input delay $pause s, display $display_id (${refresh_hz} Hz), capture $folder"
awk '/^Total frames rendered:|^Janky frames:|^95th percentile:/ {print} /^99th percentile:/ {exit}' "$folder/frames.txt"
# Android retains only a rolling window of frame timestamps. The artwork is change-driven.
# The last few slots can still contain timestamps from the previous pass through the ring.
# An actual presentation cannot precede its own intended vsync.
awk -F, -v refresh_hz="$refresh_hz" '
    BEGIN {
        frame_ms = 1000 / refresh_hz
        drop_ms = 1.5 * frame_ms
        drop_ns = drop_ms * 1e6
    }
    /^Window: / {window++}
    /^Flags,/ {
        present=0; intended=0
        for (field=1; field<=NF; field++) {
            if ($field=="DisplayPresentTime") present=field
            if ($field=="IntendedVsync") intended=field
        }
    }
    /^0,/ && present && intended && $present>$intended && $present<9e18 {
        now=$present+0
        if (last[window]>0 && now>last[window]) {
            dt=now-last[window]
            elapsed[window]+=dt; n[window]++
            if(dt>25000000) gaps[window]++
            if(dt>drop_ns) drops[window]++
        }
        if(now>last[window]) last[window]=now
    }
    END {
        for(i in n) if(n[i]>n[best]) best=i
        if(!n[best]) { print "No grid presentation timestamps available" > "/dev/stderr"; exit 1 }
        printf "Grid %.2f FPS over the last %d intervals, %d over %.2f ms (1.5x at %.2f Hz), %d over 25 ms\n",
            1e9*n[best]/elapsed[best], n[best], drops[best]+0, drop_ms, refresh_hz, gaps[best]+0
    }' "$folder/frames.txt"
awk 'FILENAME==ARGV[1] {seen[$1]=1;next} !seen[$1] {n++} END {print "Artwork updates", n+0}' "$folder/before.txt" "$folder/after.txt"
