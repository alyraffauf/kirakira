#!/usr/bin/env bash
# Render with resvg 0.50 or 0.51 and encode lossless WebP with cwebp.
set -euo pipefail
cd "$(dirname "$0")/.."
output=assets/systems
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
if [[ $# == 1 && $1 == --check ]]; then
  output="$tmp/out"
elif [[ $# != 0 ]]; then
  echo "Usage: $0 [--check]" >&2
  exit 2
fi
command -v resvg >/dev/null 2>&1 || { echo "Missing resvg 0.50 or 0.51" >&2; exit 1; }
command -v cwebp >/dev/null 2>&1 || { echo "Missing cwebp (libwebp)" >&2; exit 1; }
resvg_version=$(resvg --version)
if [[ ! "$resvg_version" =~ (^|[[:space:]])0\.5[01](\.|$) ]]; then
  echo "Warning: expected resvg 0.50 or 0.51, found $resvg_version; rendered output may differ" >&2
fi
mkdir -p "$output"
for icon in art/systems/*.svg; do
  name=${icon##*/}
  stem=${name%.svg}
  png="$tmp/$stem.png"
  webp="$stem.webp"
  resvg --width 200 "$icon" "$png"
  cwebp -quiet -lossless -z 9 "$png" -o "$output/$webp"
  if [[ $# == 1 ]] && ! cmp -s "$output/$webp" "assets/systems/$webp"; then
    echo "Stale portrait $webp. Run ./art/render.sh with resvg 0.50 or 0.51 and cwebp." >&2
    exit 1
  fi
done
