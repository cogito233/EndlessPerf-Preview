#!/usr/bin/env bash
REPO=/repo
prep_driver() {
  mkdir -p /tmp/cpbfuzz_drv
  cp /cpb/fuzz/driver.js /tmp/cpbfuzz_drv/driver.js
  node --check /tmp/cpbfuzz_drv/driver.js
}
run_driver() {
  node /tmp/cpbfuzz_drv/driver.js "$1" "$2"
}
