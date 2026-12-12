#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
sdk=${ANDROID_HOME:-$HOME/Library/Android/sdk}
if [ -n "${JAVA_HOME:-}" ]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
platform="$sdk/platforms/android-35/android.jar"
test -f "$platform" || { echo 'Missing Android SDK Platform 35' >&2; exit 1; }
mode=${1:---all}
if [[ "$mode" != --all && "$mode" != --unit && "$mode" != --properties ]] ||
   [[ $# -gt 2 || ( $# -eq 2 && "$mode" != --properties ) ]]; then
  echo 'Usage: ./test.sh [--unit | --properties [suite]]' >&2
  exit 2
fi

mkdir -p build/test-deps
work=$(mktemp -d build/test.XXXXXX)
trap 'rm -rf "$work"' EXIT
# Test jars precede the SDK's throwing JSON/XML stubs on the host JVM only.
. ./kotlin.sh
cp="$work:$stdlib"
dependency() {
  local jar="build/test-deps/${1##*/}"
  if [[ ! -f "$jar" ]]; then
    curl --fail --silent --show-error --retry 3 "https://repo.maven.apache.org/maven2/$1" -o "$work/download"
    echo "$2  $work/download" | shasum -a 256 -c - >/dev/null
    mv "$work/download" "$jar"
  else
    echo "$2  $jar" | shasum -a 256 -c - >/dev/null
  fi
  cp="$cp:$jar"
}

dependency com/vaadin/external/google/android-json/0.0.20131108.vaadin1/android-json-0.0.20131108.vaadin1.jar \
  dfb7bae2f404cfe0b72b4d23944698cb716b7665171812a0a4d0f5926c0fac79
dependency net/sf/kxml/kxml2/2.3.0/kxml2-2.3.0.jar \
  f264dd9f79a1fde10ce5ecc53221eff24be4c9331c830b7d52f2f08a7b633de2
sources=(tests/*.java tests/device/*.java)
if [[ "$mode" != --unit ]]; then
  dependency org/quicktheories/quicktheories/0.26/quicktheories-0.26.jar \
    3e2af5d5d5337608c803eb5259a2a440a61f50f5735a89bc82060fe844f5fdb8
  sources+=(tests/properties/*.java)
fi
compile_app "$work"
javac --release 17 -encoding UTF-8 -cp "$platform:$cp" -d "$work" "${sources[@]}"
run() {
  java -Xmx384m -ea -Djava.io.tmpdir="$work" -cp "$cp:$platform" "town.aly.luma.$1" "$work"
}
if [[ "$mode" != --properties ]]; then
  for test in tests/*Test.java; do
    test=${test##*/}
    run "${test%.java}"
  done
fi
if [[ "$mode" != --unit ]]; then
  export SEED=${SEED:-46133} CASES=${CASES:-1000}
  export SUITE=${2:-all}
  if ! run PropertySuite 2>&1 | tee "$work/report"; then
    log="build/failure-${work##*.}.log"
    cp "$work/report" "$log"
    echo "Saved failing seed and shrink report to $log" >&2
    exit 1
  fi
fi
