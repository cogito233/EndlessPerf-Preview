#!/usr/bin/env bash
REPO=/work/repo
export PATH="/usr/local/go/bin:$PATH"
FUZZ_DIR=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
prep_driver() {
    mkdir -p /tmp/cpbfuzz_drv
    (cd "$REPO" && go build -o /tmp/cpbfuzz_drv/zap_fuzz "$FUZZ_DIR/main.go")
}
run_driver() {
    python3 "$FUZZ_DIR/supervise.py" "$1" "$2"
}
