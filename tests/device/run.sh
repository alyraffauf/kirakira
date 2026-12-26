#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
if [[ $# == 0 ]]; then set -- home; fi
scenarios="home|move|gestures|first-run|settings|settings-defaults|library|status|swap|displays|details|item-menu|options|sessions|companion|empty-tray|full-tray|tray|platform|scraper|achievements|video|journey|open-companion|management|update|prepare-upgrade|verify-upgrade"
for screen in "$@"; do
  case "$screen" in
    fuzz-*)
      if [[ ! $screen =~ ^fuzz-[1-9][0-9]{0,8}$ || ${ANDROID_SERIAL:-} != emulator-* ||
            ${KIRAKIRA_OUT:-} != "$PWD"/build/emulator.* || ! -d $KIRAKIRA_OUT/avd ]]; then
        echo "Use ./tests/device/emulator.sh ./tests/device/run.sh fuzz-<seed> with a positive 1–9 digit seed" >&2
        exit 2
      fi ;;
    --build-only) [[ $# == 1 ]] || { echo "--build-only takes no other arguments" >&2; exit 2; } ;;
    *) [[ "|$scenarios|" == *"|$screen|"* && $screen != *"|"* ]] && continue
       echo "Usage: $0 [$scenarios|fuzz-<seed>]... or --build-only" >&2; exit 2 ;;
  esac
done
. ./android.sh
export PATH="$sdk/build-tools/35.0.0:$sdk/platform-tools:$PATH"
mkdir -p build
work=$(mktemp -d build/reader.XXXXXX)
trap 'rm -rf "$work"' EXIT
kirakira_entrypoints reader "$work/dex"
KIRAKIRA_PROFILE=${KIRAKIRA_PROFILE:-dev} ./native.sh "$work/dex" --reader
aapt2 link -I "$platform" --manifest tests/device/AndroidManifest.xml -o "$work/reader.apk"
(
  cd "$work/dex"
  zip -0 -q ../reader.apk classes*.dex lib/*/libkirakira.so
)
kirakira_align_and_sign "$work/reader.apk" "$work/test.apk"
if [[ ${1:-} == --build-only ]]; then
  mv "$work/test.apk" build/kirakira-reader.apk
  exit 0
fi
: "${ANDROID_SERIAL:?Choose the intended Android device with ANDROID_SERIAL}"
adb get-state >/dev/null
package=town.aly.kirakira.check
if adb shell pm path "$package" | grep -q '^package:'; then
  echo "Test package $package already exists" >&2
  exit 1
fi
adb install -t --no-incremental "$work/test.apk"
trap 'adb uninstall "$package" >/dev/null 2>&1 || true; rm -rf "$work"' EXIT
# Keep a single installation while checking multiple states on the same display pair.
for screen in "$@"; do
  echo "Checking $screen"
  adb shell am instrument -w -e screen "$screen" "$package/.Reader" | tee "$work/result"
  grep -q '^KiraKira accessibility passed' "$work/result"
done
