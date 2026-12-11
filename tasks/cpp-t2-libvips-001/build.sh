#!/bin/bash
# Build and install libvips from /work/repo (meson build dir /work/build, prefix /usr/local). Offline.
set -euo pipefail
ninja -C /work/build >/dev/null
ninja -C /work/build install >/dev/null
ldconfig
vips --version
