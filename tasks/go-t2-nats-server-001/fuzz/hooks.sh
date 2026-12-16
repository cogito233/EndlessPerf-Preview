#!/bin/bash
export TMPDIR=/dev/shm
REPO=/work/repo
prep_driver() {
  export PATH=/usr/local/go/bin:$PATH
  mkdir -p /tmp/cpbfuzz_drv
  local here
  here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
  (cd "$here/driver" && go build -o /tmp/cpbfuzz_drv/fuzz .)
}
run_driver() { /tmp/cpbfuzz_drv/fuzz "$1" "$2"; }
