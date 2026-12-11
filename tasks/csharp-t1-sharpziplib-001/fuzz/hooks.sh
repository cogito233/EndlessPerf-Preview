#!/usr/bin/env bash
REPO=/repo
prep_driver() {
  local src=/cpb/fuzz
  rm -rf /tmp/cpbfuzz_drv
  mkdir -p /tmp/cpbfuzz_drv
  cp "$src/Driver.csproj" "$src/Fuzz.cs" /tmp/cpbfuzz_drv/
  dotnet build /tmp/cpbfuzz_drv/Driver.csproj -c Release --nologo -v q -m:1 \
    -p:NuGetAudit=false -o /tmp/cpbfuzz_drv/out
}
run_driver() {
  local begin=$1 end=$2 rc last kind hash
  while [ "$begin" -lt "$end" ]; do
    DOTNET_PROCESSOR_COUNT=1 dotnet /tmp/cpbfuzz_drv/out/Driver.dll "$begin" "$end" \
      2>/tmp/cpbfuzz_drv/driver.err | tee /tmp/cpbfuzz_drv/driver.lines
    rc=${PIPESTATUS[0]}
    [ "$rc" -eq 0 ] && return 0
    last=$(sed -n 's/^{"i":\([0-9]*\),.*/\1/p' /tmp/cpbfuzz_drv/driver.lines | tail -1)
    if [ -n "$last" ]; then begin=$((last + 1)); fi
    # A watchdog timeout is already reported by the driver. Resource-fatal errors
    # such as .NET StackOverflowException cannot be caught inside the failed process.
    if [ "$rc" -eq 124 ]; then continue; fi
    kind=crash
    if rg -qi 'stack overflow|out of memory|OutOfMemoryException' /tmp/cpbfuzz_drv/driver.err; then kind=resource; fi
    hash=$(printf '%s' "$kind" | sha256sum | cut -c1-16)
    printf '{"i":%d,"st":"%s","h":"%s"}\n' "$begin" "$kind" "$hash"
    begin=$((begin + 1))
  done
}
