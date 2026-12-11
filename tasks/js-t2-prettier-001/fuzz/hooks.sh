#!/usr/bin/env bash
REPO=/work/repo
export REPO
FUZZ_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
prep_driver() {
  node --check "$FUZZ_DIR/driver.js" &&
    node -e 'require(process.env.REPO)'
}
run_driver() {
  node "$FUZZ_DIR/driver.js" "$1" "$2"
}
