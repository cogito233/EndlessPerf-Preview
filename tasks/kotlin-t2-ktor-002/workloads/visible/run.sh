#!/bin/bash
# visible "lines-2m": 2 MiB text bodies of 20-120 character ASCII lines, each ending in "\n", Content-Length,
# 1 warm-up + 3 timed requests on one keep-alive connection.
# Metric: body MB/s.
D=$(cd "$(dirname "$0")" && pwd)
exec "$D/run_lines.sh" --name visible --body-bytes 2097152 --min-line 20 --max-line 120 --eol lf --warm 1 --requests 3 --seed 1
