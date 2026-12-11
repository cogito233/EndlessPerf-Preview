#!/bin/bash
# Builds the driver inside the module (/work/repo/_cpbdrv/<name>, git-excluded) and runs it once.
set -e
D=$(cd "$(dirname "$0")" && pwd); N=$(basename "$D"); P=/work/repo/_cpbdrv/$N
mkdir -p $P && cp $D/main.go $P/main.go
cd /work/repo && go build -o /tmp/cpbdrv_$N ./_cpbdrv/$N
exec /tmp/cpbdrv_$N
