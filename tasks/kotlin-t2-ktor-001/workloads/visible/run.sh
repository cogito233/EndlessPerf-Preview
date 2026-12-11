#!/bin/bash
# visible "chunked-4x16m": multipart uploads without Content-Length (chunked, 64 KiB chunks): 4 parts x 16 MiB per
# request, 1 warm-up + 3 timed requests on one keep-alive connection. Metric: part payload MB/s.
D=$(cd "$(dirname "$0")" && pwd)
exec "$D/run_upload.sh" --name visible --parts 4 --part-size 16777216 --chunk 65536 --warm 1 --requests 3 --seed 1
