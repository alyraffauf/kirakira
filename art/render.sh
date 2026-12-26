#!/usr/bin/env bash
# Render with resvg 0.50 or 0.51 and encode lossless WebP with cwebp.
set -euo pipefail
cd "$(dirname "$0")/.."
shopt -s nullglob
if (( $# > 1 )) || [[ $# == 1 && $1 != --check ]]; then
  echo "Usage: $0 [--check]" >&2
  exit 2
fi
command -v resvg >/dev/null 2>&1 || { echo "Missing resvg 0.50 or 0.51" >&2; exit 1; }
command -v cwebp >/dev/null 2>&1 || { echo "Missing cwebp (libwebp)" >&2; exit 1; }
resvg_version=$(resvg --version)
if [[ ! "$resvg_version" =~ (^|[[:space:]])0\.5[01](\.|$) ]]; then
  echo "Warning: expected resvg 0.50 or 0.51, found $resvg_version; rendered output may differ" >&2
fi
mkdir -p build
tmp=$(mktemp -d build/portraits.XXXXXXXX)
trap 'rm -rf "$tmp"' EXIT
for icon in art/systems/*.svg; do
  name=${icon##*/}
  stem=${name%.svg}
  png="$tmp/$stem.png"
  webp="$stem.webp"
  resvg --width 200 "$icon" "$png"
  cwebp -quiet -lossless -z 9 "$png" -o "$tmp/$webp"
  if [[ $# == 1 ]] && ! cmp -s "$tmp/$webp" "assets/systems/$webp"; then
    echo "Stale portrait $webp. Run ./art/render.sh with resvg 0.50 or 0.51 and cwebp." >&2
    exit 1
  fi
done
if [[ $# == 1 ]]; then
  for file in assets/systems/*.webp; do
    if [[ ! -f "$tmp/${file##*/}" ]]; then
      echo "Orphaned portrait $file" >&2
      exit 1
    fi
  done
else
  mkdir -p assets/systems
  for file in "$tmp"/*.webp; do mv "$file" assets/systems/; done
fi
