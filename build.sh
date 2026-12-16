#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
if (( $# > 1 )) || [[ $# == 1 && ${1:-} != --unsigned && ${1:-} != --strict ]]; then
  echo "Usage: ./build.sh [--unsigned | --strict]" >&2
  exit 2
fi
sdk=${ANDROID_HOME:-$HOME/Library/Android/sdk}
tools="$sdk/build-tools/35.0.0"
platform="$sdk/platforms/android-35/android.jar"
if [ -n "${JAVA_HOME:-}" ]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
command -v java >/dev/null 2>&1 || { echo "Missing JDK 21: install Java or set JAVA_HOME" >&2; exit 1; }
test -f "$platform" || { echo "Set ANDROID_HOME to the Android 35 SDK" >&2; exit 1; }
mkdir -p build
work=$(mktemp -d build/work.XXXXXX)
trap 'rm -rf "$work"' EXIT
mkdir "$work/classes" "$work/dex"
"$tools/aapt2" compile --dir res -o "$work/resources.zip"
linkOptions=(-I "$platform")
if [[ ${1:-} == --strict ]]; then linkOptions+=(--debug-mode); fi
"$tools/aapt2" link "${linkOptions[@]}" --manifest AndroidManifest.xml -A assets \
  -o "$work/base.apk" "$work/resources.zip"
# shellcheck source=kotlin.sh
. ./kotlin.sh
compile_kotlin "$work/classes" "$platform:$stdlib" src/town/aly/kirakira/*.kt
jar cf "$work/kirakira.jar" -C "$work/classes" .
"$tools/d8" --release --min-api 33 --lib "$platform" --output "$work/dex" "$work/kirakira.jar" "$stdlib"
(
  cd "$work/dex"
  shopt -s nullglob
  dex=(classes*.dex)
  (( ${#dex[@]} > 0 )) || { echo "d8 produced no dex files" >&2; exit 1; }
  zip -q ../base.apk "${dex[@]}"
)
"$tools/zipalign" -f 4 "$work/base.apk" "$work/aligned.apk"
if [[ ${1:-} == --unsigned ]]; then
  mv "$work/aligned.apk" build/kirakira-unsigned.apk
  echo "$PWD/build/kirakira-unsigned.apk"
  exit 0
fi
# Keep the local signing key outside the checkout.
key="$HOME/.android/kirakira-dev.keystore"
if [ ! -f "$key" ]; then
  (umask 077; mkdir -p "$HOME/.android"
   keytool -genkeypair -keystore "$key" -alias kirakira -storepass android -keypass android \
     -keyalg RSA -keysize 3072 -validity 10000 -dname "CN=KiraKira local development")
fi
apk=build/kirakira.apk
if [[ ${1:-} == --strict ]]; then apk=build/kirakira-strict.apk; fi
"$tools/apksigner" sign --ks "$key" --ks-pass pass:android --out "$apk" "$work/aligned.apk"
"$tools/apksigner" verify "$apk"
echo "$PWD/$apk"
