#!/bin/bash
set -e
cd /work/repo
go build ./...
go vet ./unicode/bidi/ >/dev/null
