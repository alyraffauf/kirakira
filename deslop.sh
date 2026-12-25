#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

# Use the same analyzer revision locally and in CI.
rev=18337978d886e819c96e540740fe81cf1ec11c1f
tools="$PWD/build/deslop/$rev"
if [[ ! -x "$tools/bin/deslop-please" ]]; then
  cargo install --locked --debug --root "$tools" \
    --git https://github.com/deterministic-machines/deslop-please --rev "$rev" deslop-please
fi

# Check the full Cargo workspace, including the Android overrides, the host
# generator, the device-check feature and the external property test modules.
(
  cd native
  "$tools/bin/deslop-please" --lang rust --all-features
  "$tools/bin/deslop-please" --lang rust --target aarch64-linux-android
)

# Expose the Python release scripts in the hidden .github directory to discovery.
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
cp -R .github "$work/github"
touch "$work/pyproject.toml"
(cd "$work" && "$tools/bin/deslop-please" --lang python)
