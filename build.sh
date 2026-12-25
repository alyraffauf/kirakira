#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
if (( $# > 1 )) || [[ $# == 1 && ${1:-} != --unsigned && ${1:-} != --strict ]]; then
  echo "Usage: ./build.sh [--unsigned | --strict]" >&2
  exit 2
fi
. ./android.sh
tools="$sdk/build-tools/35.0.0"
out=${KIRAKIRA_APK_DIR:-"$PWD/build"}
mkdir -p build "$out"
work=$(mktemp -d build/work.XXXXXX)
trap 'rm -rf "$work"' EXIT
kirakira_entrypoints launcher "$work/dex"
./native.sh "$work/dex"
"$tools/aapt2" compile --dir res -o "$work/resources.zip"
linkOptions=(-I "$platform")
if [[ ${1:-} == --strict ]]; then linkOptions+=(--debug-mode); fi
"$tools/aapt2" link "${linkOptions[@]}" --manifest AndroidManifest.xml -A assets \
  -o "$work/base.apk" "$work/resources.zip"
(
  cd "$work/dex"
  zip -0 -q ../base.apk classes*.dex
)

mode=${1:-}
kirakira_package() {
  local name=$1
  shift
  cp "$work/base.apk" "$work/package.apk"
  (
    cd "$work/dex"
    zip -0 -q ../package.apk "$@"
  )
  "$tools/zipalign" -P 16 -f 4 "$work/package.apk" "$work/aligned.apk"
  "$tools/zipalign" -c -P 16 4 "$work/aligned.apk"
  if [[ $mode == --unsigned ]]; then
    name+=-unsigned
    mv "$work/aligned.apk" "$out/$name.apk"
  else
    kirakira_sign_local "$work/aligned.apk" "$work/signed.apk"
    mv "$work/signed.apk" "$out/$name.apk"
  fi
  echo "$out/$name.apk"
}

# Package the exact same DEX, resources and ARM64 binary a second time.
# Local builds with an explicit ABI list keep their original single output.
if [[ $mode != --strict && -z ${KIRAKIRA_ABIS:-} ]]; then
  kirakira_package kirakira-arm64-v8a lib/arm64-v8a/libkirakira.so
fi
name=kirakira
if [[ $mode == --strict ]]; then name=kirakira-strict; fi
libs=("$work"/dex/lib/*/libkirakira.so)
kirakira_package "$name" "${libs[@]#"$work/dex/"}"
