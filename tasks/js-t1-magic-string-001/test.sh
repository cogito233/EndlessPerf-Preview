#!/usr/bin/env bash
# magic-string unit tests (mocha against the built dist/).
set -euo pipefail
cd /repo
./node_modules/.bin/mocha --reporter dot
