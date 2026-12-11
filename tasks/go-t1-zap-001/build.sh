#!/bin/bash
set -e
cd /work/repo
go build ./...
go vet ./zapcore ./buffer . >/dev/null
