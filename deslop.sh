#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

# v0.2.0 predates the Kotlin frontend. Pin the first Kotlin-capable revision.
rev=18337978d886e819c96e540740fe81cf1ec11c1f
tools="$PWD/build/deslop/$rev"
if [[ ! -x "$tools/bin/deslop-please" ]]; then
  cargo install --locked --debug --root "$tools" \
    --git https://github.com/deterministic-machines/deslop-please --rev "$rev" deslop-please
fi

# Discovery needs build manifests and skips hidden directories. Stage the actual
# working sources, including the Python release checks, without modifying the tree.
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
cp -R src tests "$work/"
cp -R .github "$work/github"
touch "$work/build.gradle.kts" "$work/pyproject.toml"
(cd "$work" && "$tools/bin/deslop-please")
