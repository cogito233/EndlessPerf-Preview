#!/bin/bash
# Build (and install) the crc32 package with Go 1.7.6, offline. Workloads compile against the installed package.
set -euo pipefail
cd /work/go/src/crc32
go version
go vet . 2>&1 | head -20 || true
go install crc32
echo "built crc32 ($(ls -1 /work/go/pkg/linux_amd64/crc32.a))"
