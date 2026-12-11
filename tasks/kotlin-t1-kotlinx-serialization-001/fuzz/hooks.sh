#!/usr/bin/env bash
REPO=/work/repo
fuzz_classpath() {
    printf '%s' "$REPO/core/build/classes/kotlin/jvm/main:$REPO/formats/json/build/classes/kotlin/jvm/main:$REPO/formats/json-okio/build/classes/kotlin/jvm/main:$REPO/formats/json-io/build/classes/kotlin/jvm/main:$(cat /work/deps.txt)"
}
prep_driver() {
    local fuzz_dir
    fuzz_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
    mkdir -p /tmp/cpbfuzz_drv
    javac -nowarn -encoding UTF-8 -cp "$(fuzz_classpath)" -d /tmp/cpbfuzz_drv "$fuzz_dir/Fuzz.java"
}
run_driver() {
    java -Xms128m -Xmx1g -Xss4m -XX:+UseSerialGC -XX:ActiveProcessorCount=1 \
        -cp "/tmp/cpbfuzz_drv:$(fuzz_classpath)" Fuzz "$1" "$2"
}
