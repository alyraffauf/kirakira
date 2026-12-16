#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
sdk=${ANDROID_HOME:-$HOME/Library/Android/sdk}
if [ -n "${JAVA_HOME:-}" ]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
platform="$sdk/platforms/android-35/android.jar"
test -f "$platform" || { echo 'Missing Android SDK Platform 35' >&2; exit 1; }

mkdir -p build/lint
work=$(mktemp -d build/lint.XXXXXX)
trap 'rm -rf "$work"' EXIT
# shellcheck source=kotlin.sh
. ./kotlin.sh
jar=detekt-cli-1.23.8-all.jar
fetch_jar "io/gitlab/arturbosch/detekt/detekt-cli/1.23.8/$jar" \
  3afe89a11120303c73c9bdda3d8fe558dd9070a6937d27819ddc04b275381245 "build/lint/$jar"

if ! java -jar "build/lint/$jar" --input src --config .github/detekt.yml \
  --classpath "$platform:$stdlib" --jvm-target 17 --base-path "$PWD" \
  --report html:build/lint/detekt.html --report txt:"$work/report.txt"; then
  if [[ -f "$work/report.txt" ]]; then
    grep -Ev '^(LongMethod|CyclomaticComplexMethod|MagicNumber) ' "$work/report.txt" || true
  fi
  exit 1
fi
echo "Detekt report: build/lint/detekt.html"
