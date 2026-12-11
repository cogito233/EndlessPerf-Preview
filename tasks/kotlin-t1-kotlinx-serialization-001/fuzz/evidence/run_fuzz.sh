#!/usr/bin/env bash
set -euo pipefail
label=${1:?result label}
count=${2:-8192}
seed=${3:-424242}
evidence=/audit/out/task/fuzz/evidence
printf 'bash /audit/tools/fuzz.sh %s %s\n' "$count" "$seed" > "$evidence/$label-command.txt"
sha256sum /audit/out/task/fuzz/Fuzz.java > "$evidence/$label-driver.sha256"
date +%s.%N > "$evidence/$label-clock.txt"
bash /audit/tools/fuzz.sh "$count" "$seed" > "$evidence/$label.jsonl"
date +%s.%N >> "$evidence/$label-clock.txt"
