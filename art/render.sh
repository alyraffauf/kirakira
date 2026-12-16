#!/usr/bin/env bash
# Render with resvg 0.50 or 0.51.
set -euo pipefail
cd "$(dirname "$0")/.."
output=assets/systems
if [[ $# == 1 && $1 == --check ]]; then
  output=$(mktemp -d)
  trap 'rm -rf "$output"' EXIT
elif [[ $# != 0 ]]; then
  echo "Usage: $0 [--check]" >&2
  exit 2
fi
command -v resvg >/dev/null 2>&1 || { echo "Missing resvg 0.50 or 0.51" >&2; exit 1; }
resvg_version=$(resvg --version)
if [[ ! "$resvg_version" =~ (^|[[:space:]])0\.5[01](\.|$) ]]; then
  echo "Warning: expected resvg 0.50 or 0.51, found $resvg_version; rendered output may differ" >&2
fi
mkdir -p "$output"
for icon in art/systems/*.svg; do
  name=${icon##*/}
  png=${name%.svg}.png
  resvg --width 200 "$icon" "$output/$png"
  if [[ $# == 1 ]] && ! cmp -s "$output/$png" "assets/systems/$png"; then
    echo "Stale portrait $png. Run ./art/render.sh with resvg 0.50 or 0.51." >&2
    exit 1
  fi
done
