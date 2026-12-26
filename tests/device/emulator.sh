#!/usr/bin/env bash
# Run a command against a fresh two-screen KiraKira install, then discard the AVD.
set -euo pipefail
cd "$(dirname "$0")/../.."
. ./cargo.sh
if [[ -z ${KIRAKIRA_AVD_IMAGE:-} || ! -x ${ANDROID_HOME:-}/emulator/emulator ]]; then
  echo 'Run nix develop .#emulator -c ./tests/device/emulator.sh [command ...]' >&2
  exit 2
fi
export PATH="$ANDROID_HOME/platform-tools:$PATH"
if [[ $(uname -s) == Linux && ( ! -r /dev/kvm || ! -w /dev/kvm ) ]]; then
  echo 'Android Emulator needs read and write access to /dev/kvm. Check KVM and your group permissions.' >&2
  exit 1
fi
if [[ -n ${KIRAKIRA_UPGRADE_FROM:-} && ( ! -f "$KIRAKIRA_UPGRADE_FROM" || ${KIRAKIRA_FIRST_RUN:-0} == 1 ) ]]; then
  echo 'KIRAKIRA_UPGRADE_FROM needs an existing APK and the default sample library.' >&2
  exit 2
fi
if [[ ${KIRAKIRA_LOCK_emulator:-0} != 1 ]]; then
  kirakira_with_lock --exec emulator "$KIRAKIRA_EMULATOR_SLOTS" "$PWD/tests/device/emulator.sh" "$@"
fi
mkdir -p build
KIRAKIRA_OUT=$(mktemp -d "$PWD/build/emulator.XXXXXXXX")
export KIRAKIRA_OUT
echo "Emulator artifacts: $KIRAKIRA_OUT"
export ANDROID_AVD_HOME="$KIRAKIRA_OUT/avd"
mkdir "$ANDROID_AVD_HOME"
name="kirakira_${KIRAKIRA_OUT##*.}"
pid=
port_lock=
trap '
  trap "" INT TERM HUP
  if [[ -n $pid ]]; then
    kill "$pid" 2>/dev/null || true
    for ((attempt=0; attempt<50; attempt++)); do
      kill -0 "$pid" 2>/dev/null || break
      sleep 0.1
    done
    if (( attempt == 50 )); then kill -9 "$pid" 2>/dev/null || true; fi
    wait "$pid" 2>/dev/null || true
  fi
  if [[ -n $port_lock ]]; then rmdir "$port_lock"; fi
  rm -rf "$ANDROID_AVD_HOME"
' EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
trap 'exit 129' HUP

avd="$ANDROID_AVD_HOME/$name.avd"
# Only a disposable, headless AVD is needed. Use the system image pinned
# by the dev shell and the emulator's own hardware defaults.
IFS=';' read -r kind target tag abi <<<"$KIRAKIRA_AVD_IMAGE"
image="$kind/$target/$tag/$abi"
if [[ $kind != system-images || -z $target || -z $tag || ! -d "$ANDROID_HOME/$image" ]]; then
  echo "Missing emulator image $KIRAKIRA_AVD_IMAGE" >&2
  exit 1
fi
case "$abi" in
  arm64-v8a) arch=arm64 ;;
  x86_64) arch=x86_64 ;;
  *) echo "Unsupported emulator ABI $abi" >&2; exit 1 ;;
esac
# Keep the emulator build separate from the APK used for handheld installs.
export KIRAKIRA_ABIS=${KIRAKIRA_ABIS:-$abi}
export KIRAKIRA_PROFILE=${KIRAKIRA_PROFILE:-dev}
apk="$KIRAKIRA_OUT/kirakira.apk"
if [[ ${KIRAKIRA_WALLPAPERS:-0} == 1 ]]; then
  if [[ -n ${KIRAKIRA_UPGRADE_FROM:-} || ${KIRAKIRA_FIRST_RUN:-0} == 1 ]]; then
    echo 'The wallpaper fixture requires a fresh sample install.' >&2
    exit 2
  fi
  KIRAKIRA_APK_DIR="$KIRAKIRA_OUT" ./build.sh --strict
  apk="$KIRAKIRA_OUT/kirakira-strict.apk"
else
  KIRAKIRA_APK_DIR="$KIRAKIRA_OUT" ./build.sh
fi
mkdir "$avd"
cat >"$ANDROID_AVD_HOME/$name.ini" <<EOF
avd.ini.encoding=UTF-8
path=$avd
target=$target
EOF
cat >"$avd/config.ini" <<EOF
avd.ini.encoding=UTF-8
avd.id=$name
avd.name=$name
image.sysdir.1=$image/
tag.id=$tag
abi.type=$abi
hw.cpu.arch=$arch
hw.cpu.ncore=4
hw.ramSize=2048
hw.lcd.width=1280
hw.lcd.height=720
hw.lcd.density=160
hw.display1.width=1280
hw.display1.height=960
hw.display1.density=240
disk.dataPartition.size=3G
EOF

unset ANDROID_SERIAL
# ADB ports are shared across worktrees on this host.
locks="$HOME/.android/kirakira-ports"
mkdir -p "$locks"
devices=$(adb devices)
ports=()
if [[ ${KIRAKIRA_LOCK_SLOT_emulator:-} =~ ^[0-9]+$ ]]; then
  preferred=$((5554 + 2 * KIRAKIRA_LOCK_SLOT_emulator))
  if (( preferred <= 5584 )); then
    ports+=("$preferred")
  fi
  start=$((5554 + 2 * KIRAKIRA_EMULATOR_SLOTS))
  for (( port = start; port <= 5584; port += 2 )); do
    ports+=("$port")
  done
  for (( port = 5554; port < start && port <= 5584; port += 2 )); do
    if (( port != preferred )); then
      ports+=("$port")
    fi
  done
else
  ports=({5554..5584..2})
fi
for port in "${ports[@]}"; do
  if ! grep -q "^emulator-${port}[[:space:]]" <<<"$devices" &&
    mkdir "$locks/port-$port.lock" 2>/dev/null; then
    port_lock="$locks/port-$port.lock"
    export ANDROID_SERIAL="emulator-$port"
    break
  fi
done
: "${ANDROID_SERIAL:?No free emulator ports}"
echo "Booting $name on $ANDROID_SERIAL"
"$ANDROID_HOME/emulator/emulator" -avd "$name" -port "$port" -accel on -gpu swiftshader \
  -no-window -no-audio -no-boot-anim -no-snapshot >"$KIRAKIRA_OUT/emulator.log" 2>&1 &
pid=$!

# Android exposes the presentation to DisplayManager before SurfaceFlinger
# necessarily has a capture surface. Wait for both IDs from the same boot.
read_secondary_display() {
  SECONDARY_DISPLAY=$(adb shell -n cmd display get-displays |
    tr -d '\r' | sed -n 's/^Display id \([0-9]*\): .*FLAG_PRESENTATION.*/\1/p' | head -n 1) || return 1
  [[ $SECONDARY_DISPLAY =~ ^[0-9]+$ ]] || return 1
  SECONDARY_SURFACE=$(adb shell -n dumpsys SurfaceFlinger |
    tr -d '\r' | sed -n 's/^Display \([0-9]*\) (virtual, "Emulator 2D Display").*/\1/p' | head -n 1) || return 1
  [[ $SECONDARY_SURFACE =~ ^[0-9]+$ ]]
}

deadline=$((SECONDS + 180))
until [[ $(adb shell -n getprop sys.boot_completed 2>/dev/null | tr -d '\r') == 1 ]] &&
  read_secondary_display; do
  if ! kill -0 "$pid" 2>/dev/null || (( SECONDS >= deadline )); then
    echo 'Dual-screen boot failed. Check acceleration and emulator.log.' >&2
    tail -20 "$KIRAKIRA_OUT/emulator.log" >&2
    exit 1
  fi
  sleep 1
done
# Refuse to install if another process won the port race.
if ! adb emu avd name | tr -d '\r' | grep -Fx "$name" >/dev/null; then
  echo "Unexpected AVD on $ANDROID_SERIAL" >&2
  exit 1
fi

export SECONDARY_DISPLAY SECONDARY_SURFACE

adb install --no-incremental "${KIRAKIRA_UPGRADE_FROM:-$apk}"
if [[ ${KIRAKIRA_WALLPAPERS:-0} == 1 ]]; then
  # Only this disposable debug build gets the two sample wallpapers.
  app=(adb shell -T run-as town.aly.kirakira)
  "${app[@]}" mkdir -p files/custom-art/wallpapers shared_prefs
  "${app[@]}" tee files/custom-art/wallpapers/lower.webp <assets/systems/gba.webp >/dev/null
  "${app[@]}" tee files/custom-art/wallpapers/upper.webp <assets/systems/nds.webp >/dev/null
  "${app[@]}" tee shared_prefs/kirakira.xml >/dev/null <<'XML'
<map>
  <string name="customArt.wallpaper.lower">wallpapers/lower.webp</string>
  <string name="customArt.wallpaper.upper">wallpapers/upper.webp</string>
</map>
XML
fi
adb shell -n settings put secure immersive_mode_confirmations confirmed
if [[ ${KIRAKIRA_FIRST_RUN:-0} != 1 ]]; then
  adb shell -n mkdir -p /sdcard/ROMs/roms/gba
  adb shell -n touch /sdcard/ROMs/roms/gba/Example.gba
  adb shell -n appops set --uid town.aly.kirakira MANAGE_EXTERNAL_STORAGE allow
fi
launch_display=0
kirakira_upgrade() {
  ./tests/device/run.sh prepare-upgrade &&
    adb install -r --no-incremental "$apk" &&
    adb shell -n am start -W --display 0 -n town.aly.kirakira/.Home &&
    ./tests/device/run.sh verify-upgrade
}
if (( $# == 0 )) && [[ -z ${KIRAKIRA_UPGRADE_FROM:-} ]]; then
  if [[ ${KIRAKIRA_FIRST_RUN:-0} == 1 ]]; then
    set -- ./tests/device/run.sh first-run
  else
    # Opening from the lower app drawer must still produce a usable pair.
    launch_display=$SECONDARY_DISPLAY
    set -- ./tests/device/run.sh swap
  fi
fi
adb shell -n am start -W --display "$launch_display" -n town.aly.kirakira/.Home
status=0
if (( $# )); then
  "$@" || status=$?
else
  kirakira_upgrade || status=$?
fi
adb logcat -d >"$KIRAKIRA_OUT/logcat.txt" || true
./tests/device/capture.sh final || {
  capture_status=$?
  if (( status == 0 )); then status=$capture_status; fi
}
exit "$status"
