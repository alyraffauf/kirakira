#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
if (( $# > 1 )) || [[ $# == 1 && ${1:-} != --unsigned && ${1:-} != --strict ]]; then
  echo "Usage: ./build.sh [--unsigned | --strict]" >&2
  exit 2
fi
. ./android.sh
tools="$sdk/build-tools/35.0.0"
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
compile_kotlin "$work/classes" "$platform:$stdlib" src
jar cf "$work/kirakira.jar" -C "$work/classes" .
java -cp "$tools/lib/d8.jar" com.android.tools.r8.R8 --release --min-api 33 --lib "$platform" \
  --pg-conf proguard-rules.pro --output "$work/dex" "$work/kirakira.jar" "$stdlib"
(
  cd "$work/dex"
  shopt -s nullglob
  dex=(classes*.dex)
  (( ${#dex[@]} > 0 )) || { echo "R8 produced no dex files" >&2; exit 1; }
  zip -0 -q ../base.apk "${dex[@]}"
)
"$tools/zipalign" -p -f 4 "$work/base.apk" "$work/aligned.apk"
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
