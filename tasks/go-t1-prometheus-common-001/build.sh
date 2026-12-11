#!/bin/bash
set -e
cd /work/repo
go build ./...
go vet ./model/ >/dev/null
