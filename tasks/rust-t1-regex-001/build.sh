#!/bin/bash
# Release build of the regex crate (and regex-automata) plus the test binaries used by test.sh.
set -e
cd /work/repo
cargo build --release --offline -p regex -p regex-automata
cargo test --offline --no-run -p regex --test integration -q
cargo test --offline --no-run -p regex-automata --lib -q
