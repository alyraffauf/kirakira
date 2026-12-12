#!/usr/bin/env bash
# Refresh the cached system tiles after editing a source SVG. Tested with resvg 0.50.
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p assets/systems
for icon in art/systems/*.svg; do
  name=${icon##*/}
  resvg --width 200 "$icon" "assets/systems/${name%.svg}.png"
done
