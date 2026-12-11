#!/bin/bash
# Unit tests of every package in the module (model, expfmt, config, route, promlog, version, ...).
set -e
cd /work/repo
go test -count=1 -timeout 600s ./...
