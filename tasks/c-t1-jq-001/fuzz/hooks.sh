#!/bin/bash
REPO=/work/repo
FUZZ_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
prep_driver() {
    # Python drives the already-built CLI; no target rebuild or tracked edits.
    test -x "$REPO/jq" && command -v python3 >/dev/null
}
run_driver() {
    LC_ALL=C PYTHONDONTWRITEBYTECODE=1 python3 "$FUZZ_DIR/driver.py" "$1" "$2"
}
