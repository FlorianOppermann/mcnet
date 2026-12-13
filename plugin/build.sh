#!/usr/bin/env bash
# Baut mcnet-velocity.jar ohne Gradle/Maven.
# Kompiliert gegen schmale API-Stubs (stubs/), die NICHT ins Jar kommen –
# zur Laufzeit stellt Velocity die echten Klassen bereit.
# Alternativ: echtes velocity-api-Jar als VELOCITY_API_JAR übergeben.
set -euo pipefail
cd "$(dirname "$0")"

OUT=build
rm -rf "$OUT"
mkdir -p "$OUT/stubs" "$OUT/classes"

if [[ -n "${VELOCITY_API_JAR:-}" ]]; then
  CP="$VELOCITY_API_JAR"
else
  javac --release 21 -d "$OUT/stubs" $(find stubs -name '*.java')
  CP="$OUT/stubs"
fi

javac --release 21 -Xlint:all -Xlint:-processing -Xlint:-serial -Werror -encoding UTF-8 \
  -cp "$CP" -d "$OUT/classes" $(find src/main/java -name '*.java')
cp src/main/resources/velocity-plugin.json "$OUT/classes/"
cp -r src/main/resources/web "$OUT/classes/web"
cp -r src/main/resources/map "$OUT/classes/map"
cp -r src/main/resources/stats "$OUT/classes/stats"

jar --create --file "$OUT/mcnet-velocity.jar" -C "$OUT/classes" .
echo "OK: $OUT/mcnet-velocity.jar"
