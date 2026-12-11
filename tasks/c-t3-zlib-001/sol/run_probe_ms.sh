#!/bin/bash
# Run on the timing host: single-thread multi-stream read bandwidth (sol/bwprobe_ms.c) inside the task image,
# on the task cpuset, pinned to its first CPU, holding the timing lock only for the run.
# Usage: run_probe_ms.sh <host-label> [cpus] [image]
set -e
H=${1:?host}; C=${2:-4-5}; IMG=${3:-cpb/c-t3-zlib-001:v1}; D=$(cd $(dirname $0) && pwd); B=$(mktemp -d)
docker run --rm --network none -v $D:/sol:ro -v $B:/out $IMG gcc -O2 -march=haswell /sol/bwprobe_ms.c -o /out/bw
flock ~/cpb/locks/timing.lock docker run --rm --network none --cpuset-cpus $C -v $B:/out:ro $IMG \
  taskset -c ${C%%-*} /out/bw $((1<<30)) 11 1 2 4 8 16 > $D/probe_ms_$H.jsonl
rm -rf $B
python3 - "$D/probe_ms_$H.jsonl" <<'PY'
import json,sys,statistics,collections
g=collections.defaultdict(list)
for l in open(sys.argv[1]): j=json.loads(l); g[j["streams"]].append(j["gbps"])
for k,v in sorted(g.items()):
    print(json.dumps({"streams":k,"n":len(v),"median_gbps":round(statistics.median(v),3),"best_gbps":round(max(v),3),"min_gbps":round(min(v),3)}))
PY
