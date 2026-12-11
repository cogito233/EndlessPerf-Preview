#!/bin/bash
set -e
cd /work/repo
cargo test --offline --release -q 2>&1 | tail -25
exit ${PIPESTATUS[0]}
