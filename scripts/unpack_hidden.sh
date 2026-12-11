#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
unzip -o -P "endlessperf-canary-7c1e2b9a" hidden_workloads.zip
echo "Unpacked hidden workloads into tasks/*/workloads/hidden/."
