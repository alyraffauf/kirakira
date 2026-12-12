#!/usr/bin/env bash
# Render with resvg 0.50.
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
mkdir -p "$output"
for icon in art/systems/*.svg; do
  name=${icon##*/}
  png=${name%.svg}.png
  resvg --width 200 "$icon" "$output/$png"
  if [[ $# == 1 ]] && ! cmp -s "$output/$png" "assets/systems/$png"; then
    echo "Stale portrait $png. Run ./art/render.sh with resvg 0.50." >&2
    exit 1
  fi
done
