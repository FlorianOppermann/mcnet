#!/usr/bin/env bash
# Runs all self-tests: builds the Velocity plugin, compiles the tests against its stubs,
# runs SelfTest, SelfTest2 … and finally the lobby test. Exit code ≠ 0 if anything fails.
set -euo pipefail
cd "$(dirname "$0")/.."

./plugin/build.sh >/dev/null
rm -rf build-test && mkdir build-test
javac --release 21 -encoding UTF-8 -nowarn -cp plugin/build/stubs -d build-test \
  $(find plugin/src/main/java test/de -name '*.java')
cp -r plugin/src/main/resources/web plugin/src/main/resources/map plugin/src/main/resources/stats build-test/

failed=0
for f in $(ls test/de/oppermann/mcnet/SelfTest*.java | sort -V); do
  t=$(basename "$f" .java)
  if out=$(java -cp build-test:plugin/build/stubs "de.oppermann.mcnet.$t" 2>&1); then
    echo "$t: $(echo "$out" | grep -c '^ok') checks OK"
  else
    echo "$t: FAILED"
    echo "$out" | grep -v '^ok' | tail -40
    if [[ -n "${GITHUB_ACTIONS:-}" ]]; then
      echo "$out" | grep -E '^FAIL|Exception' | head -5 | sed "s/^/::error title=$t::/"
    fi
    failed=1
  fi
done

if out=$(bash test/run-lobby-test.sh 2>&1); then
  echo "LobbyTest: $(echo "$out" | grep -c '^ok') checks OK"
else
  echo "LobbyTest: FAILED"; echo "$out" | grep -v '^ok' | tail -40; failed=1
  [[ -n "${GITHUB_ACTIONS:-}" ]] && echo "$out" | grep -E '^FAIL|error:' | head -5 | sed "s/^/::error title=LobbyTest::/"
fi
exit $failed
