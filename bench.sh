#!/usr/bin/env bash
# Start on a game grid, with Luma in the foreground. Does not launch a title.
set -eu
cd "$(dirname "$0")"
: "${ANDROID_SERIAL:?Select the Duo using ANDROID_SERIAL}"
moves=${1:-12}
pause=${2:-0.16}
case "$moves" in ''|*[!0-9]*) exit 2;; esac
case "$pause" in ''|*[!0-9.]*) exit 2;; esac
adb shell dumpsys activity activities | grep 'topResumedActivity.*town.aly.luma/.Home' >/dev/null ||
  { echo "Open Luma first" >&2; exit 1; }
mkdir -p build
folder=$(mktemp -d build/browse.XXXXXX)
# Android names the child buffer queue "bbq-wrapper". Count only the one parented
# by Luma's artwork layer, so separate status-bar refreshes do not inflate its count.
listing=$(adb shell dumpsys SurfaceFlinger --list)
parent=$(printf '%s\n' "$listing" | sed -n 's/.*{Luma artwork#\([0-9]*\) parentId=.*/\1/p')
if [ -n "$parent" ]; then
    layer=$(printf '%s\n' "$listing" | awk -v parent="$parent" '
        /{bbq-wrapper#/ { split($2,p,"="); if(p[2]+0==parent+0) {split($1,n,"{");print n[2]} }')
else
    layer=$(printf '%s\n' "$listing" | grep -E 'SurfaceView\[(town.aly.luma[^]]*)?\]\(BLAST\)' | cut -d'{' -f2 | cut -d' ' -f1)
fi
if [ -z "$layer" ] || [ "$(printf '%s\n' "$layer" | wc -l)" -ne 1 ]; then
  echo "Could not isolate the Luma artwork surface" >&2
  exit 1
fi
surface_times() {
    adb shell "dumpsys SurfaceFlinger --latency '$layer'" | awk 'NF==3 && $2>0 && $2<9e18 {print $2}'
}
surface_times > "$folder/before.txt"
adb shell "dumpsys gfxinfo town.aly.luma reset >/dev/null
for i in \$(seq 1 $moves); do input -d 0 keyevent 22; sleep $pause; done
sleep .65
dumpsys gfxinfo town.aly.luma framestats" > "$folder/frames.txt"
surface_times > "$folder/after.txt"
echo "Moves $moves, input delay $pause s, capture $folder"
awk '/^Total frames rendered:|^Janky frames:|^95th percentile:/ {print} /^99th percentile:/ {exit}' "$folder/frames.txt"
# Android retains only a rolling window of frame timestamps. The artwork is change-driven.
# The last few slots can still contain timestamps from the previous pass through the ring.
# An actual presentation cannot precede its own intended vsync.
awk -F, '/^Window: / {window++}
    /^0,/ && $22>$3 && $22<9e18 {
        now=$22+0
        if (last[window]>0 && now>last[window]) {
            dt=now-last[window]
            elapsed[window]+=dt; n[window]++
            if(dt>25000000) gaps[window]++
        }
        if(now>last[window]) last[window]=now
    }
    END {
        for(i in n) if(n[i]>n[best]) best=i
        if(!n[best]) exit 1
        printf "Grid %.2f FPS over the last %d intervals, %d over 25 ms\n",1e9*n[best]/elapsed[best],n[best],gaps[best]
    }' "$folder/frames.txt"
awk 'FILENAME==ARGV[1] {seen[$1]=1;next} !seen[$1] {n++} END {print "Artwork updates", n+0}' "$folder/before.txt" "$folder/after.txt"
