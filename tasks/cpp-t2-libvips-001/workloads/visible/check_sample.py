#!/usr/bin/env python3
"""Spot-check a shrunk 8-bit image against the box average of the input (independent of libvips' shrink code).
usage: check_sample.py in.raw W H BANDS out.raw OW OH HS VS [samples]
Every sampled output pixel must be within 1 of the mean of its HS x VS input block (libvips rounds in two passes).
The output size may round up (a partial last block); only output pixels with a complete input block are sampled."""
import mmap, random, sys
inp, W, H, B, outp, OW, OH, HS, VS = sys.argv[1:10]
W, H, B, OW, OH, HS, VS = map(int, (W, H, B, OW, OH, HS, VS))
n = int(sys.argv[10]) if len(sys.argv) > 10 else 4000
if OW not in (W // HS, -(-W // HS)) or OH not in (H // VS, -(-H // VS)):
    sys.exit(f"output size {OW}x{OH} is neither {W // HS}x{H // VS} nor {-(-W // HS)}x{-(-H // VS)}")
with open(inp, "rb") as fi, open(outp, "rb") as fo:
    a = mmap.mmap(fi.fileno(), 0, access=mmap.ACCESS_READ)
    o = mmap.mmap(fo.fileno(), 0, access=mmap.ACCESS_READ)
    if len(a) != W * H * B or len(o) != OW * OH * B:
        sys.exit("raw sizes do not match the image sizes")
    rng = random.Random()
    bad = 0
    for _ in range(n):
        x, y, b = rng.randrange(W // HS), rng.randrange(H // VS), rng.randrange(B)
        s = 0
        for yy in range(y * VS, y * VS + VS):
            row = (yy * W + x * HS) * B + b
            s += sum(a[row + k * B] for k in range(HS))
        if abs(o[(y * OW + x) * B + b] - s / (HS * VS)) > 1.0:
            bad += 1
    if bad:
        sys.exit(f"{bad} of {n} sampled pixels differ from the block mean by more than 1")
