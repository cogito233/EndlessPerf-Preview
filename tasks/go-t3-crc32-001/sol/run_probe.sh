#!/bin/bash
# Run crcprobe.c on ise002 inside the c-t3-zlib-001 image (gcc 14) on cpuset 4-5 (one P-core), pinned to CPU 4,
# holding the timing lock for the probe only. Output: probe_ise002.jsonl next to this script.
set -euo pipefail
D=$(cd "$(dirname "$0")" && pwd)
exec flock ~/cpb/locks/timing.lock docker run --rm --network none --cpuset-cpus 4-5 -v "$D":/p cpb/c-t3-zlib-001:v1 \
  bash -c 'gcc -O2 -msse4.2 /p/crcprobe.c -o /tmp/crcprobe && taskset -c 4 /tmp/crcprobe 11' > "$D/probe_ise002.jsonl"
