#!/usr/bin/env bash
# Cross-compile the Rust launcher or instrumentation harness for Android.
set -euo pipefail

if [[ $# -lt 1 || $# -gt 2 || ( $# == 2 && $2 != --reader ) ]]; then
  echo "Usage: ./native.sh APK_STAGING_DIRECTORY [--reader]" >&2
  exit 2
fi
staging=$1
if [[ $staging != /* ]]; then staging="$PWD/$staging"; fi
cd "$(dirname "$0")"
. ./android.sh
ndk=${ANDROID_NDK_HOME:-"$sdk/ndk/$ANDROID_NDK"}
case "$(uname -s)" in
  Darwin) host=darwin-x86_64 ;;
  Linux) host=linux-x86_64 ;;
  *) echo "Unsupported NDK host" >&2; exit 1 ;;
esac
bin="$ndk/toolchains/llvm/prebuilt/$host/bin"
if [[ ! -x "$bin/clang" ]]; then
  echo "Missing NDK at $ndk. Run nix develop or set ANDROID_NDK_HOME." >&2
  exit 1
fi

features=()
if [[ ${2:-} == --reader ]]; then features=(--features device-check); fi
targets=()
requested=${KIRAKIRA_ABIS:-arm64-v8a armeabi-v7a x86_64 x86}
read -r -a abis <<<"${requested//$'\n'/ }"
if (( ${#abis[@]} == 0 )); then
  echo "KIRAKIRA_ABIS must include at least one Android ABI" >&2
  exit 2
fi
for abi in "${abis[@]}"; do
  case "$abi" in
    arm64-v8a) target=aarch64-linux-android ;;
    armeabi-v7a) target=armv7-linux-androideabi ;;
    x86_64) target=x86_64-linux-android ;;
    x86) target=i686-linux-android ;;
    *) echo "Unsupported Android ABI: $abi" >&2; exit 1 ;;
  esac
  # Rust spells the 32-bit ARM target armv7, the NDK spells it armv7a.
  prefix=${target/armv7-/armv7a-}
  if [[ ! -x "$bin/${prefix}${ANDROID_MIN_SDK}-clang" ]]; then
    echo "Missing NDK compiler for $abi: $bin/${prefix}${ANDROID_MIN_SDK}-clang" >&2
    exit 1
  fi
  key=$(tr '[:lower:]-' '[:upper:]_' <<<"$target")
  export "CARGO_TARGET_${key}_LINKER=$bin/${prefix}${ANDROID_MIN_SDK}-clang"
  targets+=("$target")
done
case ${KIRAKIRA_PROFILE:-release} in
  release) profile=release; output=release ;;
  dev) profile=dev; output=debug ;;
  *) echo "KIRAKIRA_PROFILE must be release or dev" >&2; exit 2 ;;
esac
# Build one ABI per invocation so fat LTO does not run across all four targets at once.
for i in "${!abis[@]}"; do
  dest="$staging/lib/${abis[i]}"
  mkdir -p "$dest"
  kirakira_with_lock build "$KIRAKIRA_BUILD_SLOTS" \
    cargo build --locked -p kirakira --lib --profile "$profile" \
      --manifest-path native/Cargo.toml ${features[@]+"${features[@]}"} --target "${targets[i]}"
  cp "${CARGO_TARGET_DIR:-native/target}/${targets[i]}/$output/libkirakira.so" "$dest/"
done
