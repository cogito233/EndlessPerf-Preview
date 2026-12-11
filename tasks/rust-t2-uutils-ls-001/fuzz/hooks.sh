#!/bin/bash
REPO=/work/repo
FUZZ_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
prep_driver() {
    test -x /work/ls || return 1
    mkdir -p /tmp/cpbfuzz_drv
    cp "$FUZZ_DIR/driver.py" /tmp/cpbfuzz_drv/driver.py
}
run_driver() {
    python3 /tmp/cpbfuzz_drv/driver.py "$1" "$2"
}
