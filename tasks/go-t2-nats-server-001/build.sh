#!/bin/bash
# Build nats-server from /work/repo (offline). Produces /work/nats-server.
set -euo pipefail
cd /work/repo
go build -o /work/nats-server .
echo "built /work/nats-server ($(/work/nats-server --version))"
