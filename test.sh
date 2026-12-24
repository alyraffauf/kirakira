#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
mode=${1:---all}
suite=${2:-all}
if [[ "$mode" != --all && "$mode" != --unit && "$mode" != --properties ]] ||
   [[ $# -gt 2 || ( $# -eq 2 && "$mode" != --properties ) ]]; then
  echo 'Usage: ./test.sh [--unit | --properties [suite]]' >&2
  exit 2
fi

run=(cargo test --locked --manifest-path native/Cargo.toml --workspace --lib --bins)
if [[ $mode == --unit ]]; then
  exec "${run[@]}" -- --skip properties::
fi

# Keep negative seeds usable. Proptest expects the unsigned representation.
seed=${SEED:-46133}
cases=${CASES:-1000}
if [[ ! $seed =~ ^-?[0-9]+$ || ! $cases =~ ^[1-9][0-9]{0,9}$ ]] || (( cases > 2147483647 )); then
  echo 'SEED must be an integer and CASES must be a positive 32-bit integer' >&2
  exit 2
fi
# Bash printf treats a leading zero as octal. Strip it before converting.
digits=${seed#-}
digits=${digits#"${digits%%[!0]*}"}
if [[ $seed == -* ]]; then seed=-${digits:-0}; else seed=${digits:-0}; fi
if ! printf -v PROPTEST_RNG_SEED '%u' "$seed" 2>/dev/null; then
  echo 'SEED must fit in 64 bits' >&2
  exit 2
fi
export PROPTEST_RNG_SEED KIRAKIRA_TEST_CASES="$cases" PROPTEST_DISABLE_FAILURE_PERSISTENCE=1
# The Rust suites scale disk-heavy cases separately from in-memory histories.
unset PROPTEST_CASES
if [[ $suite != all ]]; then
  path=(tests/properties/*/"$suite.rs")
  if [[ ! $suite =~ ^[a-z]+$ || $suite == mod || ! -f ${path[0]} ]]; then
    echo "Unknown property suite '$suite'. Choose one of" >&2
    sed -n 's/^mod \([a-z]*\);$/  \1/p' tests/properties/*/mod.rs >&2
    exit 2
  fi
  group=${path[0]%/*}
  run+=("properties::${group##*/}::${suite}::")
elif [[ $mode == --properties ]]; then
  run+=(properties::)
fi

mkdir -p build
work=$(mktemp -d build/test.XXXXXX)
trap 'rm -rf "$work"' EXIT
replay="SEED=$seed CASES=$cases ./test.sh $mode"
if [[ $suite != all ]]; then replay+=" $suite"; fi
if ! { echo "$replay"; "${run[@]}"; } 2>&1 | tee "$work/report"; then
  log="build/failure-${work##*.}.log"
  mv "$work/report" "$log"
  echo "Saved failing seed and shrink report to $log" >&2
  echo "$replay" >&2
  exit 1
fi
