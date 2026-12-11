#!/bin/bash
set -e
cd /work/repo
cargo test --offline -q -p regex-syntax --lib
cargo test --offline -q -p regex --test integration
