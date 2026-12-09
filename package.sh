#!/usr/bin/env bash
# Builds both plugins and assembles the install bundle dist/mcnet.zip
# (unpack on the server and run ./install.sh <your-minecraft-name>).
set -euo pipefail
cd "$(dirname "$0")"

./plugin/build.sh
./lobby/build.sh

rm -rf dist && mkdir -p dist/mcnet/velocity/plugins dist/mcnet/lobby
cp deploy/docker-compose.yml deploy/install.sh deploy/node-install.sh deploy/import-server.sh deploy/bedrock.sh dist/mcnet/
cp -r deploy/velocity/config dist/mcnet/velocity/
cp plugin/build/mcnet-velocity.jar dist/mcnet/velocity/plugins/
cp lobby/build/mcnet-lobby.jar dist/mcnet/lobby/
cp deploy/mcnet README.md README.de.md LICENSE THIRD_PARTY_NOTICES.md dist/mcnet/
grep -o '"version": *"[^"]*"' plugin/src/main/resources/velocity-plugin.json | sed -E 's/.*"([^"]*)"$/\1/' > dist/mcnet/VERSION
chmod +x dist/mcnet/*.sh dist/mcnet/mcnet
(cd dist && zip -qr mcnet.zip mcnet)
echo "OK: dist/mcnet.zip"
