#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
. ./cargo.sh

# Use the same analyzer revision locally and in CI.
rev=18337978d886e819c96e540740fe81cf1ec11c1f
analyzer=$(kirakira_install_tool "$KIRAKIRA_CACHE_DIR/deslop/$rev" deslop-please \
  --git https://github.com/deterministic-machines/deslop-please --rev "$rev" deslop-please)

# Check the full Cargo workspace, including the Android overrides, the host
# generator, the device-check feature and the external property test modules.
# shellcheck disable=SC2016
kirakira_with_lock build "$KIRAKIRA_BUILD_SLOTS" bash -euo pipefail -c '
  bin=$1
  cd native
  "$bin" --lang rust --all-features
  "$bin" --lang rust --target aarch64-linux-android
' _ "$analyzer"

# Expose the Python release scripts in the hidden .github directory to discovery.
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
cp -R .github "$work/github"
touch "$work/pyproject.toml"
(cd "$work" && "$analyzer" --lang python)
