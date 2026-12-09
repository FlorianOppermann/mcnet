#!/usr/bin/env bash
# Lobby-Test: Stubs + Test-Ersatz (test/lobby-stubs) übersetzen, dann LobbyTest starten.
set -euo pipefail
cd "$(dirname "$0")/.."
rm -rf build-ltest && mkdir -p build-ltest/stubsrc build-ltest/stubs build-ltest/classes
cp -r lobby/stubs/. build-ltest/stubsrc/ && cp -r test/lobby-stubs/. build-ltest/stubsrc/
javac --release 21 -nowarn -encoding UTF-8 -d build-ltest/stubs $(find build-ltest/stubsrc -name '*.java')
javac --release 21 -nowarn -encoding UTF-8 -cp build-ltest/stubs -d build-ltest/classes $(find lobby/src/main/java test/lobby -name '*.java')
java -cp build-ltest/classes:build-ltest/stubs de.oppermann.mcnet.lobby.LobbyTest
