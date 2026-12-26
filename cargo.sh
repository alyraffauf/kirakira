# shellcheck shell=bash
# Shared tool cache, compiler parallelism defaults, and host-wide lock pools.
if [[ ${KIRAKIRA_CARGO_ENV:-0} == 1 ]]; then
  return 0
fi
KIRAKIRA_CARGO_ENV=1

kirakira_cache_dir() {
  local dir=${KIRAKIRA_CACHE_DIR:-}
  if [[ -z $dir ]]; then
    if [[ -n ${XDG_CACHE_HOME:-} ]]; then
      dir="$XDG_CACHE_HOME/kirakira"
    elif [[ -n ${HOME:-} ]]; then
      dir="$HOME/.cache/kirakira"
    else
      dir="$PWD/build/cache"
    fi
  fi
  if ! mkdir -p "$dir" 2>/dev/null; then
    dir="$PWD/build/cache"
    mkdir -p "$dir"
  fi
  (cd "$dir" && pwd -P)
}

kirakira_lock_dir() {
  local dir=${KIRAKIRA_LOCK_DIR:-}
  if [[ -z $dir ]]; then
    local base=${XDG_RUNTIME_DIR:-${TMPDIR:-/tmp}}
    dir="${base%/}/kirakira-locks-$(id -u)"
  fi
  mkdir -p "$dir"
  (cd "$dir" && pwd -P)
}

kirakira_positive_int() {
  local name=$1 value=$2
  if [[ ! $value =~ ^[1-9][0-9]*$ ]]; then
    echo "$name must be a positive integer" >&2
    return 2
  fi
}

KIRAKIRA_CACHE_DIR=$(kirakira_cache_dir)
KIRAKIRA_LOCK_DIR=$(kirakira_lock_dir)
export KIRAKIRA_CACHE_DIR KIRAKIRA_LOCK_DIR
export CARGO_BUILD_JOBS=${CARGO_BUILD_JOBS:-4}
export RUST_TEST_THREADS=${RUST_TEST_THREADS:-4}
export KIRAKIRA_BUILD_SLOTS=${KIRAKIRA_BUILD_SLOTS:-1}
export KIRAKIRA_EMULATOR_SLOTS=${KIRAKIRA_EMULATOR_SLOTS:-2}
kirakira_positive_int KIRAKIRA_BUILD_SLOTS "$KIRAKIRA_BUILD_SLOTS" || return
kirakira_positive_int KIRAKIRA_EMULATOR_SLOTS "$KIRAKIRA_EMULATOR_SLOTS" || return

# Run a command while holding one slot from a named host-wide lock pool.
# Pass --exec before the pool name to replace the calling shell with the supervisor.
# Re-entrant calls in the same pool run immediately to prevent nested deadlocks.
# Python keeps the lock FD uninherited (close_fds=True) so background daemons
# such as adb server cannot hold a slot open after the command exits.
kirakira_with_lock() {
  local replace=0
  if [[ ${1:-} == --exec ]]; then
    replace=1
    shift
  fi
  local pool=$1 slots=$2
  shift 2
  local guard="KIRAKIRA_LOCK_${pool}"
  if [[ ${!guard:-0} == 1 ]]; then
    if (( replace )); then
      exec "$@"
    fi
    "$@"
    return $?
  fi
  if ! command -v python3 >/dev/null 2>&1; then
    echo "python3 is required to coordinate parallel KiraKira builds and emulators" >&2
    return 1
  fi
  local script
  script=$(cat <<'PY'
import fcntl, os, signal, subprocess, sys, time

lock_dir, pool, slots_s, guard = sys.argv[1:5]
cmd = sys.argv[5:]
slots = int(slots_s)
fd = None
slot = None
announced = False
while fd is None:
    for index in range(slots):
        path = os.path.join(lock_dir, f"{pool}-{index}.lock")
        cand = os.open(path, os.O_CREAT | os.O_RDWR, 0o600)
        try:
            fcntl.flock(cand, fcntl.LOCK_EX | fcntl.LOCK_NB)
            fd = cand
            slot = index
            break
        except BlockingIOError:
            os.close(cand)
    if fd is None:
        if not announced:
            sys.stderr.write(f"Waiting for kirakira {pool} slot (max {slots})...\n")
            sys.stderr.flush()
            announced = True
        time.sleep(0.2)

env = os.environ.copy()
env[guard] = "1"
env[f"KIRAKIRA_LOCK_SLOT_{pool}"] = str(slot)
interactive = sys.stdin.isatty()
child = subprocess.Popen(
    cmd,
    env=env,
    close_fds=True,
    start_new_session=not interactive,
)

def forward(signum, _frame):
    try:
        if interactive:
            child.send_signal(signum)
        else:
            os.killpg(child.pid, signum)
    except ProcessLookupError:
        pass

signal.signal(signal.SIGTERM, forward)
signal.signal(signal.SIGHUP, forward)
if interactive:
    signal.signal(signal.SIGINT, signal.SIG_IGN)
else:
    signal.signal(signal.SIGINT, forward)

code = child.wait()
os.close(fd)
sys.exit(128 - code if code < 0 else code)
PY
)
  if (( replace )); then
    exec python3 -c "$script" "$KIRAKIRA_LOCK_DIR" "$pool" "$slots" "$guard" "$@"
  fi
  python3 -c "$script" "$KIRAKIRA_LOCK_DIR" "$pool" "$slots" "$guard" "$@"
}

# Install a pinned Cargo executable into a shared cache directory once across worktrees.
kirakira_install_tool() {
  local root=$1 executable=$2
  shift 2
  if [[ ! -x "$root/bin/$executable" ]]; then
    # shellcheck disable=SC2016
    kirakira_with_lock build "$KIRAKIRA_BUILD_SLOTS" bash -euo pipefail -c '
      root=$1 executable=$2
      shift 2
      if [[ -x "$root/bin/$executable" ]]; then
        exit 0
      fi
      mkdir -p "$root/bin"
      stage=$(mktemp -d "$root/install.XXXXXXXX")
      trap '\''rm -rf "$stage"'\'' EXIT
      CARGO_TARGET_DIR="$stage/target" cargo install --locked --debug --root "$stage" "$@" >&2
      mv -f "$stage/bin/$executable" "$root/bin/$executable"
    ' _ "$root" "$executable" "$@" || return
  fi
  printf '%s\n' "$root/bin/$executable"
}
