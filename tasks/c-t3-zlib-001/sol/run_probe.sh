#!/bin/bash
# Run on the timing host: measures sustained single-core read bandwidth inside the task image,
# on the task cpuset, holding the timing lock. Usage: run_probe.sh <host-label> [cpus]
set -e
H=${1:?host}; C=${2:-4-5}; D=$(cd $(dirname $0) && pwd)
flock ~/cpb/locks/timing.lock docker run --rm --network none --cpuset-cpus $C -v $D:/sol:ro cpb/c-t3-zlib-001:v1 \
  bash -c 'gcc -O2 -march=haswell /sol/bwprobe.c -o /tmp/bw && taskset -c '"${C%%-*}"' /tmp/bw $((1<<30)) 21' > $D/probe_$H.jsonl
python3 - "$D/probe_$H.jsonl" <<'PY'
import json,sys,statistics
v=[json.loads(l)["gbps"] for l in open(sys.argv[1])]
print(json.dumps({"n":len(v),"median_gbps":round(statistics.median(v),3),"best_gbps":round(max(v),3),"min_gbps":round(min(v),3)}))
PY
