#!/bin/bash
set -e
cd /work/build && ctest --output-on-failure -j4
# round-trip a few corpus files at the slow levels with the bundled gzip tool
for f in dickens xml; do
  for l in 10 12; do
    head -c 1000000 /work/corpus/$f > /tmp/t.in
    ./programs/libdeflate-gzip -$l -c /tmp/t.in | ./programs/libdeflate-gzip -d -c > /tmp/t.out
    cmp /tmp/t.in /tmp/t.out
  done
done
echo "round-trip ok"
