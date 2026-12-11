#!/bin/bash
set -e
cd /work/build && ctest --output-on-failure -j4
