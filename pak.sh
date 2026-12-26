#!/usr/bin/env bash
# Cross-compile KiraKira for ARM64 NextUI handhelds and assemble the pak.
set -euo pipefail
cd "$(dirname "$0")"
. ./cargo.sh
if (( $# > 0 )); then
  echo "Usage: ./pak.sh" >&2
  exit 2
fi

# A static musl binary runs whatever libc the device ships. Rust's bundled
# lld links it without a C cross toolchain.
target=aarch64-unknown-linux-musl
key=CARGO_TARGET_AARCH64_UNKNOWN_LINUX_MUSL
export "${key}_LINKER=rust-lld"
export "${key}_RUSTFLAGS=-C linker-flavor=ld.lld -C link-self-contained=yes"

# Speed over binary size for the software renderer; Android keeps opt-level="s".
kirakira_with_lock build "$KIRAKIRA_BUILD_SLOTS" \
  env CARGO_PROFILE_RELEASE_OPT_LEVEL=3 cargo build --locked --release -p kirakira --bin kirakira \
    --target "$target" --manifest-path native/Cargo.toml

# Unzip at the root of the SD card. NextUI lists the pak under Tools.
out=build/nextui
pak="$out/Tools/tg5040/KiraKira.pak"
rm -rf "$out" build/KiraKira-nextui.zip
mkdir -p "$pak/assets" "$pak/licenses"
cp "${CARGO_TARGET_DIR:-native/target}/$target/release/kirakira" nextui/launch.sh "$pak/"
cp -R assets/glyphs assets/systems assets/nunito.ttf "$pak/assets/"
cp LICENSE.md assets/*.txt "$pak/licenses/"
cp nextui/Rust-notices.txt "$pak/licenses/Rust-notices-NextUI.txt"
# Rust links its bundled musl 1.2.5 libc into the binary.
cp nextui/musl-COPYRIGHT.txt "$pak/licenses/"
(cd "$out" && zip -qr ../KiraKira-nextui.zip Tools)
echo "Built build/KiraKira-nextui.zip"
