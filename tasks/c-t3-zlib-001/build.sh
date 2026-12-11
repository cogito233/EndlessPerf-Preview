#!/bin/bash
# Static zlib build for the target machine family: -O2 -march=haswell (AVX2, FMA, BMI2; runs on ise001/2/3).
set -e
cd /work/repo
if [ ! -f Makefile ] || [ ! -f .cpb_configured ]; then
  CFLAGS="-O2 -march=haswell" ./configure --static >/dev/null
  touch .cpb_configured
fi
make -j4 libz.a example minigzip >/dev/null
