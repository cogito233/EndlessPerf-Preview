#!/bin/bash
REPO=/work/repo
FUZZ_SRC=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
prep_driver() {
    mkdir -p /tmp/cpbfuzz_drv || return 1
    cp "$FUZZ_SRC/driver.py" /tmp/cpbfuzz_drv/driver.py || return 1
    python3 -m py_compile /tmp/cpbfuzz_drv/driver.py || return 1
    [ -x "${HUGO:-/work/hugo}" ]
}
run_driver() {
    python3 /tmp/cpbfuzz_drv/driver.py "$1" "$2"
}
