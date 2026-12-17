#!/usr/bin/env bash
# Run a command against a fresh two-screen KiraKira install, then discard the AVD.
set -euo pipefail
cd "$(dirname "$0")/../.."
if [[ -z ${KIRAKIRA_AVD_IMAGE:-} || ! -x ${ANDROID_HOME:-}/emulator/emulator ]]; then
  echo 'Run nix develop .#emulator -c ./tests/device/emulator.sh [command ...]' >&2
  exit 2
fi
export PATH="$ANDROID_HOME/platform-tools:$PATH"
if [[ $(uname -s) == Linux && ( ! -r /dev/kvm || ! -w /dev/kvm ) ]]; then
  echo 'Android Emulator needs read and write access to /dev/kvm. Check KVM and your group permissions.' >&2
  exit 1
fi
./build.sh

KIRAKIRA_OUT=$(mktemp -d "$PWD/build/emulator.XXXXXXXX")
export KIRAKIRA_OUT
echo "Emulator artifacts: $KIRAKIRA_OUT"
export ANDROID_AVD_HOME="$KIRAKIRA_OUT/avd"
mkdir "$ANDROID_AVD_HOME"
name="kirakira_${KIRAKIRA_OUT##*.}"
pid=
trap '
  if [[ -n $pid ]]; then
    kill "$pid" 2>/dev/null || true
    wait "$pid" || true
  fi
  rm -rf "$ANDROID_AVD_HOME"
' EXIT
trap 'exit 130' INT TERM HUP

avd="$ANDROID_AVD_HOME/$name.avd"
avdmanager create avd -n "$name" -p "$avd" -k "$KIRAKIRA_AVD_IMAGE" <<<no
# Configure the emulator's virtual presentation display alongside the built-in panel.
perl -pi -e '
  s/^hw\.lcd\.width=.*/hw.lcd.width=1280/;
  s/^hw\.lcd\.height=.*/hw.lcd.height=720/;
  s/^hw\.display1\.width=.*/hw.display1.width=1280/;
  s/^hw\.display1\.height=.*/hw.display1.height=960/;
  s/^hw\.display1\.density=.*/hw.display1.density=240/;
  s/^disk\.dataPartition\.size=.*/disk.dataPartition.size=3G/;
' "$avd/config.ini"

unset ANDROID_SERIAL
devices=$(adb devices)
for port in {5554..5584..2}; do
  if ! grep -q "^emulator-${port}[[:space:]]" <<<"$devices"; then
    export ANDROID_SERIAL="emulator-$port"
    break
  fi
done
: "${ANDROID_SERIAL:?No free emulator ports}"
echo "Booting $name on $ANDROID_SERIAL"
"$ANDROID_HOME/emulator/emulator" -avd "$name" -port "$port" -accel on -gpu swiftshader \
  -no-window -no-audio -no-boot-anim -no-snapshot >"$KIRAKIRA_OUT/emulator.log" 2>&1 &
pid=$!

# ADB comes online before Android and the secondary display are ready.
deadline=$((SECONDS + 180))
until [[ $(adb shell -n getprop sys.boot_completed 2>/dev/null) == 1 ]] &&
  adb shell -n cmd display get-displays | grep 'FLAG_PRESENTATION' >/dev/null; do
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

# Android routes input by logical display ID and screencap by SurfaceFlinger ID.
SECONDARY_DISPLAY=$(adb shell -n cmd display get-displays |
  sed -n 's/^Display id \([0-9]*\): .*FLAG_PRESENTATION.*/\1/p')
SECONDARY_SURFACE=$(adb shell -n dumpsys SurfaceFlinger |
  sed -n 's/^Display \([0-9]*\) (virtual, "Emulator 2D Display").*/\1/p')
export SECONDARY_DISPLAY SECONDARY_SURFACE
: "${SECONDARY_DISPLAY:?Missing presentation display}" "${SECONDARY_SURFACE:?Missing virtual surface}"

adb install --no-incremental build/kirakira.apk
adb shell -n settings put secure immersive_mode_confirmations confirmed
if [[ ${KIRAKIRA_FIRST_RUN:-0} != 1 ]]; then
  adb shell -n mkdir -p /sdcard/ROMs/roms/gba
  adb shell -n touch /sdcard/ROMs/roms/gba/Example.gba
  adb shell -n appops set --uid town.aly.kirakira MANAGE_EXTERNAL_STORAGE allow
fi
adb shell -n am start -W --display 0 -n town.aly.kirakira/.Home
if (( $# == 0 )); then
  set -- ./tests/device/run.sh swap
fi
status=0
"$@" || status=$?
adb logcat -d >"$KIRAKIRA_OUT/logcat.txt" || true
./tests/device/capture.sh final
exit "$status"
