#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
case "${1:-home}" in
  home|settings|swap|details|options|sessions|companion|empty-tray|--build-only) ;;
  *) echo "Usage: $0 [home|settings|swap|details|options|sessions|companion|empty-tray|--build-only]" >&2; exit 2 ;;
esac
sdk=${ANDROID_HOME:-$HOME/Library/Android/sdk}
if [ -n "${JAVA_HOME:-}" ]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
command -v java >/dev/null 2>&1 || { echo "Missing JDK 21: install Java or set JAVA_HOME" >&2; exit 1; }
export PATH="$sdk/build-tools/35.0.0:$sdk/platform-tools:$PATH"
platform="$sdk/platforms/android-35/android.jar"
key="$HOME/.android/kirakira-dev.keystore"
test -f "$key" || { echo 'Run ./build.sh first' >&2; exit 1; }
mkdir -p build
work=$(mktemp -d build/reader.XXXXXX)
trap 'rm -rf "$work"' EXIT
mkdir "$work/classes" "$work/dex"
# shellcheck source=kotlin.sh
. ./kotlin.sh
compile_kotlin "$work/classes" "$platform:$stdlib" tests/device/Reader.kt
jar cf "$work/test.jar" -C "$work/classes" .
aapt2 link -I "$platform" --manifest tests/device/AndroidManifest.xml -o "$work/reader.apk"
d8 --release --min-api 33 --lib "$platform" --output "$work/dex" "$work/test.jar" "$stdlib"
(
  cd "$work/dex"
  shopt -s nullglob
  dex=(classes*.dex)
  (( ${#dex[@]} > 0 )) || { echo "d8 produced no dex files" >&2; exit 1; }
  zip -q ../reader.apk "${dex[@]}"
)
zipalign -f 4 "$work/reader.apk" "$work/aligned.apk"
apksigner sign --ks "$key" --ks-pass pass:android --out "$work/test.apk" "$work/aligned.apk"
apksigner verify "$work/test.apk"
if [[ ${1:-} == --build-only ]]; then
  mv "$work/test.apk" build/kirakira-reader.apk
  exit 0
fi
adb get-state >/dev/null
package=town.aly.kirakira.check
if adb shell pm path "$package" | grep -q '^package:'; then
  echo "Test package $package already exists" >&2
  exit 1
fi
adb install -t --no-incremental "$work/test.apk"
trap 'adb uninstall "$package"; rm -rf "$work"' EXIT
adb shell am instrument -w -e screen "${1:-home}" "$package/.Reader" | tee "$work/result"
grep -q '^KiraKira accessibility passed' "$work/result"
