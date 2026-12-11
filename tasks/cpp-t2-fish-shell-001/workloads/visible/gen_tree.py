#!/usr/bin/env python3
"""Create a directory tree for the completion workload. Deterministic for a given spec.
usage: gen_tree.py <root> dirs=N files=M"""
import os, sys
root = sys.argv[1]
o = dict(a.split("=", 1) for a in sys.argv[2:])
dirs, files = int(o.get("dirs", 0)), int(o.get("files", 0))
os.makedirs(root, exist_ok=True)
for i in range(dirs):
    os.makedirs(os.path.join(root, f"dir{i:05d}"), exist_ok=True)
for i in range(files):
    open(os.path.join(root, f"file{i:05d}.txt"), "w").close()
