#!/usr/bin/env bash
set -eu
cd "$(dirname "$0")"
sdk=${ANDROID_HOME:-$HOME/Library/Android/sdk}
if [ -n "${JAVA_HOME:-}" ]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
cp="$sdk/platforms/android-35/android.jar"
mkdir -p build
work=$(mktemp -d build/test.XXXXXX)
trap 'rm -rf "$work"' EXIT
javac -encoding UTF-8 -cp "$cp" -d "$work" src/town/aly/luma/*.java tests/LibraryTest.java
java -cp "$work:$cp" town.aly.luma.LibraryTest "$work"
