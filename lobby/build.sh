#!/usr/bin/env bash
# Baut mcnet-lobby.jar gegen schmale API-Stubs (stubs/), die nicht ins Jar kommen.
set -euo pipefail
cd "$(dirname "$0")"
rm -rf build && mkdir -p build/stubs build/classes
javac --release 21 -d build/stubs $(find stubs -name '*.java')
javac --release 21 -Xlint:all -Xlint:-processing -Xlint:-serial -Werror -encoding UTF-8 \
  -cp build/stubs -d build/classes $(find src/main/java -name '*.java')
cp src/main/resources/plugin.yml build/classes/
jar --create --file build/mcnet-lobby.jar -C build/classes .
echo "OK: build/mcnet-lobby.jar"
