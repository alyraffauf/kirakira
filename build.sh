#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
sdk=${ANDROID_HOME:-$HOME/Library/Android/sdk}
tools="$sdk/build-tools/35.0.0"
platform="$sdk/platforms/android-35/android.jar"
if [ -n "${JAVA_HOME:-}" ]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
test -f "$platform" || { echo "Set ANDROID_HOME to the Android 35 SDK" >&2; exit 1; }
mkdir -p build
work=$(mktemp -d build/work.XXXXXX)
trap 'rm -rf "$work"' EXIT
mkdir "$work/classes" "$work/dex"
"$tools/aapt2" compile --dir res -o "$work/resources.zip"
"$tools/aapt2" link -I "$platform" --manifest AndroidManifest.xml -A assets \
  -o "$work/base.apk" "$work/resources.zip"
. ./kotlin.sh
compile_kotlin "$work/classes" "$platform:$stdlib" src/town/aly/kirakira/*.kt
jar cf "$work/kirakira.jar" -C "$work/classes" .
"$tools/d8" --release --min-api 33 --lib "$platform" --output "$work/dex" "$work/kirakira.jar" "$stdlib"
(cd "$work/dex" && zip -q ../base.apk classes.dex)
"$tools/zipalign" -f 4 "$work/base.apk" "$work/aligned.apk"
# Per-machine development key. Never distribute this key or put it in the repo.
key="$HOME/.android/kirakira-dev.keystore"
if [ ! -f "$key" ]; then
  (umask 077; mkdir -p "$HOME/.android"
   keytool -genkeypair -keystore "$key" -alias kirakira -storepass android -keypass android \
     -keyalg RSA -keysize 3072 -validity 10000 -dname "CN=KiraKira local development")
fi
"$tools/apksigner" sign --ks "$key" --ks-pass pass:android --out build/kirakira.apk "$work/aligned.apk"
"$tools/apksigner" verify build/kirakira.apk
echo "$PWD/build/kirakira.apk"
