#!/bin/bash
# Build the hugo binary (offline, non-extended). Produces /work/hugo.
set -euo pipefail
cd /work/repo
go build -o /work/hugo .
/work/hugo version
