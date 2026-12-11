#!/bin/bash
# Release build of the csv crate (library + tests).
set -e
cd /work/repo
cargo build --offline --release
cargo test --offline --release --no-run -q
