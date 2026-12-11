#!/bin/bash
set -e
cd /work/repo
go test -count=1 -timeout 600s . ./zapcore/... ./buffer/...
