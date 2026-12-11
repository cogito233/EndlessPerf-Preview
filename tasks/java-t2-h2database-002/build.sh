#!/bin/bash
# Build H2 from /work/repo (offline). Produces /work/h2.jar.
set -euo pipefail
cd /work/repo/h2
mvn -B -q -o -DskipTests -Dmaven.javadoc.skip=true package
cp "$(ls target/h2-*.jar | grep -v -e sources -e javadoc | head -1)" /work/h2.jar
echo "built /work/h2.jar"
