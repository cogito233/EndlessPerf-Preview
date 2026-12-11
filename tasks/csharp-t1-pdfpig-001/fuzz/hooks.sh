#!/usr/bin/env bash
REPO=/repo
FUZZ_SOURCE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
FUZZ_BUILD=/tmp/cpbfuzz_drv
prep_driver() {
  mkdir -p "$FUZZ_BUILD"
  cp "$FUZZ_SOURCE"/*.cs "$FUZZ_SOURCE"/*.csproj "$FUZZ_BUILD/"
  dotnet build "$FUZZ_BUILD/Fuzz.csproj" -c Release --nologo -v q -p:NuGetAudit=false -o "$FUZZ_BUILD/out"
}
run_driver() {
  local first=$1 end=$2 rc last failed kind hx core
  local transcript="$FUZZ_BUILD/progress.$$" errors="$FUZZ_BUILD/errors.$$"
  core=$(awk '/Cpus_allowed_list/ {split($2,a,/[-,]/); print a[1]}' /proc/self/status)
  taskset -c "$core" dotnet "$FUZZ_BUILD/out/Fuzz.dll" "$first" "$end" 2>"$errors" | tee "$transcript"
  rc=${PIPESTATUS[0]}
  if [ "$rc" -ne 0 ] && rg -qi 'stack overflow|out of memory|OutOfMemoryException' "$errors"; then
    last=$(sed -n 's/^{"i":\([0-9]*\),.*/\1/p' "$transcript" | tail -1)
    failed=$first; [ -z "$last" ] || failed=$((last+1))
    kind=System.OutOfMemoryException
    if rg -qi 'stack overflow' "$errors"; then kind=System.StackOverflowException; fi
    hx=$(printf '%s' "$kind" | sha256sum | cut -c1-16)
    printf '{"i":%s,"st":"resource","h":"%s"}\n' "$failed" "$hx"
    return 0
  fi
  return "$rc"
}
