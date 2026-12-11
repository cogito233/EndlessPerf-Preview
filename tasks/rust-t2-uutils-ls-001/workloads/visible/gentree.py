#!/usr/bin/env python3
"""Generate a deterministic source-tree-like directory tree for the walk workloads.

usage: gentree.py <root> <seed> <shape> <n_files> [needle_every]
shape: chromium  - mixed depth (1-12) and fan-out, 0-40 files per dir, a few very wide dirs
       wide      - a handful of directories holding tens of thousands of entries each, shallow
       deep      - long narrow chains (depth up to 40) with few files per level
       vendor    - many small packages (depth 3-6) under a few top-level dirs, many .gitignore-free dot dirs
Files get small text contents; every `needle_every`-th file contains the line "cpb_needle_<seed>".
Writes next to the tree (not inside it): <root>.manifest (sha256 of the sorted relative file list, file count, needle
count), <root>.list (the sorted list, LC_ALL=C order) and <root>.dirs (directories that hold files).
"""
import hashlib, os, random, sys

root, seed, shape, nfiles = sys.argv[1], int(sys.argv[2]), sys.argv[3], int(sys.argv[4])
needle_every = int(sys.argv[5]) if len(sys.argv) > 5 else 0
rng = random.Random(seed)
SYL = ["base", "net", "ui", "gfx", "core", "util", "test", "third_party", "src", "lib", "impl", "common", "chrome",
       "browser", "render", "v8", "blink", "skia", "media", "gpu", "ipc", "mojo", "content", "tools", "data", "web"]
EXT = [".cc", ".h", ".py", ".js", ".json", ".md", ".txt", ".gn", ".rs", ".java", ".png", ".html", ".css", ".mm"]

def name(ext=True):
    n = rng.choice(SYL) + "_" + rng.choice(SYL) + ("_%d" % rng.randint(0, 999) if rng.random() < 0.5 else "")
    return n + (rng.choice(EXT) if ext else "")

files, made, seen = [], 0, set()
def mkfiles(d, k):
    global made
    for _ in range(k):
        if made >= nfiles:
            return
        f = os.path.join(d, name())
        if f in seen:
            continue
        seen.add(f)
        files.append(f)
        made += 1

def build(d, depth, budget_dirs):
    """depth-first random tree"""
    if made >= nfiles:
        return
    os.makedirs(d, exist_ok=True)
    if shape == "chromium":
        mkfiles(d, rng.choice([0, 1, 2, 4, 8, 12, 20, 40]))
        if depth < 12:
            sub = rng.choice([0, 0, 1, 2, 3, 4, 6, 10, 16]) if depth > 1 else 24
            if rng.random() < 0.004:
                mkfiles(d, 3000)      # an occasional huge generated-files dir
            for _ in range(sub):
                build(os.path.join(d, name(False)), depth + 1, budget_dirs)
    elif shape == "deep":
        mkfiles(d, rng.choice([1, 2, 3]))
        if depth < 40:
            for _ in range(1 if depth > 2 else 40):
                build(os.path.join(d, name(False)), depth + 1, budget_dirs)
    elif shape == "vendor":
        if depth == 0:
            for _ in range(6):
                build(os.path.join(d, name(False)), 1, budget_dirs)
        elif depth == 1:
            for i in range(400):
                build(os.path.join(d, "pkg-%s-%d" % (rng.choice(SYL), i)), 2, budget_dirs)
        else:
            mkfiles(d, rng.choice([1, 3, 5, 9]))
            if depth < 6:
                for _ in range(rng.choice([0, 1, 2, 3])):
                    build(os.path.join(d, rng.choice(["src", "lib", "dist", "test", ".github", "docs"]) + str(depth)), depth + 1, budget_dirs)

if shape == "wide":
    os.makedirs(root, exist_ok=True)
    per = nfiles // 6
    for i in range(6):
        d = os.path.join(root, "gen%d" % i)
        os.makedirs(d, exist_ok=True)
        for j in range(per):
            files.append(os.path.join(d, "f%06d_%s" % (j, name())))
        for j in range(30):
            sd = os.path.join(d, "sub%d" % j)
            os.makedirs(sd, exist_ok=True)
            for k in range(20):
                f = os.path.join(sd, "%02d_%s" % (k, name()))
                if f not in seen:
                    seen.add(f)
                    files.append(f)
else:
    while made < nfiles:
        build(os.path.join(root, "r%d" % rng.randint(0, 10**6)), 0, 0)

needles = 0
for i, f in enumerate(files):
    with open(f, "w") as fh:
        if needle_every and i % needle_every == 0:
            fh.write("// header\ncpb_needle_%d\n" % seed)
            needles += 1
        else:
            fh.write("// %d\n" % i)
rel = sorted((os.path.relpath(f, root) for f in files), key=lambda x: x.encode())
h = hashlib.sha256(("\n".join(rel) + "\n").encode()).hexdigest()
with open(root.rstrip("/") + ".manifest", "w") as fh:
    fh.write("%s %d %d\n" % (h, len(rel), needles))
with open(root.rstrip("/") + ".list", "w") as fh:
    fh.write("\n".join(rel) + "\n")
dirs = sorted({os.path.dirname(r) for r in rel if os.path.dirname(r)})
with open(root.rstrip("/") + ".dirs", "w") as fh:
    fh.write("\n".join(dirs) + "\n")
print(h, len(rel), needles)
