#!/bin/bash
# Build Caddy from /work/repo (offline). Produces /work/caddy.
set -euo pipefail
cd /work/repo/cmd/caddy
go build -o /work/caddy .
echo "built /work/caddy"
