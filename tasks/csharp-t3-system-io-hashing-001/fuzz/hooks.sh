#!/usr/bin/env bash
REPO=/work/repo
FUZZ_SOURCE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
prep_driver() {
  local d=/tmp/cpbfuzz_drv
  rm -rf "$d"
  mkdir -p "$d"
  cp "$FUZZ_SOURCE/Fuzz.csproj" "$FUZZ_SOURCE/Program.cs" "$d/"
  dotnet build "$d/Fuzz.csproj" -c Release -o "$d/out" --nologo -v q >"$d/build.log" 2>&1 || { cat "$d/build.log" >&2; return 1; }
}
run_driver() {
  # A case watchdog inside the driver bounds synchronous calls too.
  local d=/tmp/cpbfuzz_drv rc last next st typ h
  local err
  err=$(mktemp /tmp/cpbfuzz-error.XXXXXX)
  dotnet "$d/out/Fuzz.dll" "$1" "$2" 2>"$err" | tee "$d/last.jsonl"
  rc=${PIPESTATUS[0]}
  if [ "$rc" -ne 0 ]; then
    last=$(sed -n 's/^{"i":\([0-9]*\),.*/\1/p' "$d/last.jsonl" | tail -1)
    next=${last:-$(( $1 - 1 ))}; next=$((next + 1))
    st=crash; typ=Crash
    if rg -qi 'stack overflow|stackoverflow' "$err"; then
      st=resource; typ=System.StackOverflowException
    elif [ "$rc" -eq 137 ] || rg -qi 'out of memory|outofmemory' "$err"; then
      st=resource; typ=System.OutOfMemoryException
    fi
    h=$(printf '%s' "$typ" | sha256sum); h=${h:0:16}
    printf '{"i":%d,"st":"%s","h":"%s"}\n' "$next" "$st" "$h"
  fi
  rm -f "$err"
  # The harness resumes at the line after the last emitted case.
  return 0
}
