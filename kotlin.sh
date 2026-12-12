# Sourced by build.sh and test.sh after creating their temporary work directory.
# Keep the compiler off the APK and use exactly the same standard library in tests.
mkdir -p build/kotlin-deps
compiler_cp=
while read -r digest path; do
  file="build/kotlin-deps/${path##*/}"
  if [[ ! -f "$file" ]]; then
    curl --fail --silent --show-error --retry 3 "https://repo.maven.apache.org/maven2/$path" -o "$work/download"
    echo "$digest  $work/download" | shasum -a 256 -c - >/dev/null
    mv "$work/download" "$file"
  else
    echo "$digest  $file" | shasum -a 256 -c - >/dev/null
  fi
  compiler_cp="${compiler_cp:+$compiler_cp:}$file"
  if [[ "$path" == */kotlin-stdlib/* ]]; then stdlib=$file; fi
done < kotlin.lock

compile_kotlin() {
  local output=$1 classpath=$2
  shift 2
  java -cp "$compiler_cp" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
    -jvm-target 17 -no-stdlib -no-reflect -classpath "$classpath" \
    -d "$output" "$@"
}
