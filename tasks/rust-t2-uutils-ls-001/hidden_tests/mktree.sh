#!/bin/bash
# Deterministic small tree with every file type ls distinguishes, fixed sizes/modes/mtimes.
set -eu
R=$1; rm -rf "$R"; mkdir -p "$R"; cd "$R"
mkdir -p src/lib "Docs" .hidden emptydir "sp ace" deep/a/b/c
printf 'hello\n' > README; printf '%0300d' 0 > src/big.bin; printf 'x' > src/lib/Mod.rs; printf 'yy' > src/lib/mod.rs
printf '#!/bin/sh\n' > run.sh; chmod 755 run.sh; printf 'z' > .hidden/secret; printf 'q' > "sp ace/f g.txt"
printf 'Ü' > Docs/Ärger.md; printf 'abc' > Docs/zeta.TXT; printf '1' > deep/a/b/c/leaf
ln -s src link_dir; ln -s README link_file; ln -s nowhere link_dangling; mkfifo pipe; chmod 600 src/lib/Mod.rs
chmod 1777 emptydir
i=0
while IFS= read -r p; do i=$((i+1)); touch -h -d "2020-01-0$(( (i % 9) + 1 )) 0$(( i % 10 )):1$(( i % 6 )):00" "$p"; done < <(find . -mindepth 1 | LC_ALL=C sort -r)
touch -d "2020-01-01 00:00:00" .
