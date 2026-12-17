# shellcheck shell=bash
# Shared by the APK build, host checks, and device tests.
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
if [[ -z $sdk ]]; then
  case $(uname -s) in
    Darwin) sdk="$HOME/Library/Android/sdk" ;;
    Linux) sdk="$HOME/Android/Sdk" ;;
    *) echo 'Set ANDROID_HOME to the Android 35 SDK' >&2; exit 1 ;;
  esac
fi
platform="$sdk/platforms/android-35/android.jar"
if [[ ! -f $platform ]]; then
  echo "Missing $platform. Run nix develop or set ANDROID_HOME to the Android 35 SDK." >&2
  exit 1
fi
if [[ -n ${JAVA_HOME:-} ]]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
command -v java >/dev/null || { echo 'Missing JDK 21. Run nix develop or set JAVA_HOME.' >&2; exit 1; }
