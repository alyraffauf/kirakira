# shellcheck shell=bash
# Sourced by the build and test scripts after creating their temporary work directory.
# shellcheck disable=SC2154
fetch_jar() {
  local path=$1 digest=$2 file=$3
  if [[ -f "$file" ]]; then
    echo "$digest  $file" | shasum -a 256 -c - >/dev/null
    return
  fi

  # Shared CI runners can hit Maven Central's rate limit. Both sources use the same pin.
  if ! curl --fail --silent --show-error "https://repo.maven.apache.org/maven2/$path" -o "$work/download"; then
    echo "Trying Google's Maven Central mirror for ${path##*/}" >&2
    curl --fail --silent --show-error --retry 3 "https://maven-central.storage-download.googleapis.com/maven2/$path" -o "$work/download"
  fi
  echo "$digest  $work/download" | shasum -a 256 -c - >/dev/null
  mv "$work/download" "$file"
}

# Keep the compiler off the APK and use exactly the same standard library in tests.
mkdir -p build/kotlin-deps
compiler_cp=
while read -r digest path; do
  file="build/kotlin-deps/${path##*/}"
  fetch_jar "$path" "$digest" "$file"
  compiler_cp="${compiler_cp:+$compiler_cp:}$file"
  # shellcheck disable=SC2034
  if [[ "$path" == */kotlin-stdlib/* ]]; then stdlib=$file; fi
done < kotlin.lock

compile_kotlin() {
  local output=$1 classpath=$2
  shift 2
  java -cp "$compiler_cp" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
    -Werror -jvm-target 17 -no-stdlib -no-reflect -classpath "$classpath" \
    -d "$output" "$@"
}
