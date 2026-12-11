#!/bin/bash
REPO=/work/repo
FUZZ_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
prep_driver() {
    local drv=/tmp/cpbfuzz_drv
    mkdir -p "$drv/src"
    cp "$FUZZ_DIR/main.rs" "$drv/src/main.rs"
    cp /work/drv.Cargo.lock "$drv/Cargo.lock"
    cat > "$drv/Cargo.toml" <<'TOML'
[package]
name = "cpbfuzz_serde_json"
version = "0.0.0"
edition = "2021"
[dependencies]
serde_json = { path = "/work/repo" }
serde = { version = "1", features = ["derive"] }
TOML
    CARGO_TARGET_DIR="$drv/target" cargo build --manifest-path "$drv/Cargo.toml" --offline --release -q
}
run_driver() {
    python3 "$FUZZ_DIR/supervisor.py" /tmp/cpbfuzz_drv/target/release/cpbfuzz_serde_json "$1" "$2"
}
