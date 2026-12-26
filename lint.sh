#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
. ./cargo.sh
cargo fmt --all --manifest-path native/Cargo.toml --check
kirakira_with_lock build "$KIRAKIRA_BUILD_SLOTS" \
  cargo clippy --manifest-path native/Cargo.toml --locked --workspace --all-features --all-targets -- -D warnings

. ./android.sh
mkdir -p build
work=$(mktemp -d build/lint.XXXXXX)
trap 'rm -rf "$work"' EXIT
kirakira_entrypoints launcher "$work/launcher"
kirakira_entrypoints reader "$work/reader"
