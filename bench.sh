#!/usr/bin/env bash
# Start on a game grid, with KiraKira in the foreground. Does not launch a title.
set -eu
cd "$(dirname "$0")"
: "${ANDROID_SERIAL:?Select a handheld using ANDROID_SERIAL}"
moves=${1:-12}
pause=${2:-0.16}
case "$moves" in ''|*[!0-9]*) exit 2;; esac
case "$pause" in ''|*[!0-9.]*) exit 2;; esac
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
surface_times > "$folder/before.txt"
adb shell "dumpsys gfxinfo town.aly.kirakira reset >/dev/null
for i in \$(seq 1 $moves); do input -d 0 keyevent 22; sleep $pause; done
sleep .65
dumpsys gfxinfo town.aly.kirakira framestats" > "$folder/frames.txt"
surface_times > "$folder/after.txt"
echo "Moves $moves, input delay $pause s, capture $folder"
awk '/^Total frames rendered:|^Janky frames:|^95th percentile:/ {print} /^99th percentile:/ {exit}' "$folder/frames.txt"
# Android retains only a rolling window of frame timestamps. The artwork is change-driven.
# The last few slots can still contain timestamps from the previous pass through the ring.
# An actual presentation cannot precede its own intended vsync.
awk -F, '/^Window: / {window++}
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
        }
        if(now>last[window]) last[window]=now
    }
    END {
        for(i in n) if(n[i]>n[best]) best=i
        if(!n[best]) { print "No grid presentation timestamps available" > "/dev/stderr"; exit 1 }
        printf "Grid %.2f FPS over the last %d intervals, %d over 25 ms\n",1e9*n[best]/elapsed[best],n[best],gaps[best]
    }' "$folder/frames.txt"
awk 'FILENAME==ARGV[1] {seen[$1]=1;next} !seen[$1] {n++} END {print "Artwork updates", n+0}' "$folder/before.txt" "$folder/after.txt"
