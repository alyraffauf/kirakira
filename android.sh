# shellcheck shell=bash
# Shared by the APK build, host checks, and device tests.
export ANDROID_API=35
export ANDROID_BUILD_TOOLS=35.0.0
export ANDROID_NDK=28.2.13676358
export ANDROID_MIN_SDK=33
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
if [[ -z $sdk ]]; then
  case $(uname -s) in
    Darwin) sdk="$HOME/Library/Android/sdk" ;;
    Linux) sdk="$HOME/Android/Sdk" ;;
    *) echo "Set ANDROID_HOME to the Android $ANDROID_API SDK" >&2; exit 1 ;;
  esac
fi
export tools="$sdk/build-tools/$ANDROID_BUILD_TOOLS"
platform="$sdk/platforms/android-$ANDROID_API/android.jar"
if [[ ! -f $platform ]]; then
  echo "Missing $platform. Run nix develop or set ANDROID_HOME to the Android $ANDROID_API SDK." >&2
  exit 1
fi

# Keep the assembler and local signer out of the Android library and off
# the user's PATH. Cargo resolves their transitive dependencies from each
# published lockfile. A version change gets a new cache directory.
kirakira_tool() (
  local package=$1 version=$2 executable=$3
  shift 3
  local root="$PWD/build/tools/$package-$version"
  if [[ ! -x "$root/bin/$executable" ]]; then
    mkdir -p "$root/bin" || return
    local stage
    stage=$(mktemp -d "$root/install.XXXXXXXX") || return
    trap 'rm -rf "$stage"' EXIT
    cargo install --locked --debug --root "$stage" --version "=$version" "$@" "$package" >&2 || return
    mv -f "$stage/bin/$executable" "$root/bin/$executable" || return
  fi
  printf '%s\n' "$root/bin/$executable"
)

kirakira_entrypoints() (
  local kind=$1 out=$2 assembler
  mkdir -p "$out"
  local stage
  stage=$(mktemp -d "$out/stage.XXXXXXXX")
  trap 'rm -rf "$stage"' EXIT
  cargo run --quiet --locked --manifest-path native/Cargo.toml -p kirakira-entrypoints -- \
    "$platform" "$kind" "$stage/src.smali"
  assembler=$(kirakira_tool smali 0.7.0 smali2dex --example smali2dex)
  "$assembler" "$stage/src.smali" "$out/classes.dex"
  [[ -s $out/classes.dex ]] || { echo "Missing DEX for $kind" >&2; return 1; }
)

# Keep the local development identity across upgrades and concurrent builds.
# The temporary private key never enters the checkout.
kirakira_development_key() (
  local key=$1 temp
  umask 077
  mkdir -p "$HOME/.android"
  temp=$(mktemp -d "$HOME/.android/kirakira.XXXXXXXX")
  trap 'rm -rf "$temp"' EXIT
  openssl req -x509 -newkey rsa:3072 -nodes -days 10000 \
    -subj "/CN=KiraKira local development" -keyout "$temp/key.pem" -out "$temp/cert.pem"
  openssl pkcs12 -export -name kirakira -inkey "$temp/key.pem" -in "$temp/cert.pem" \
    -out "$temp/dev.p12" -passout pass:android
  ln "$temp/dev.p12" "$key" || test -f "$key"
)

kirakira_sign_local() {
  local source=$1 apk=$2 signer key="$HOME/.android/kirakira-dev.keystore"
  if [[ ! -f $key ]]; then kirakira_development_key "$key"; fi
  signer=$(kirakira_tool apksigner 1.0.2 apksigner)
  "$signer" sign --ks "$key" --ks-key-alias kirakira --ks-pass pass:android \
    --v4-signing-enabled false --out "$apk" "$source"
  "$signer" verify "$apk"
  "$tools/zipalign" -c -P 16 4 "$apk"
}

kirakira_align_and_sign() {
  local source=$1 output=$2 mode=${3:-}
  local aligned="${source%/*}/aligned.apk" zipalign="$tools/zipalign"
  "$zipalign" -P 16 -f 4 "$source" "$aligned"
  "$zipalign" -c -P 16 4 "$aligned"
  if [[ $mode == --unsigned ]]; then
    mv "$aligned" "$output"
  else
    kirakira_sign_local "$aligned" "$output"
  fi
}
