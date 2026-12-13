#!/usr/bin/env bash
# Bedrock-Crossplay für mcnet: Geyser + Floodgate auf Velocity installieren oder aktualisieren.
# Bedrock-Spieler (Handy, Konsole, Windows-Bedrock) brauchen kein Java-Konto; ihr Name
# bekommt einen Punkt davor (z. B. .Steve) – so auch in Whitelist und Befehlen.
#
#   sudo mcnet bedrock       (oder: bash bedrock.sh) einrichten bzw. auf die neueste Version bringen
set -euo pipefail
cd "$(dirname "$0")"

info() { echo -e "\033[1;32m==>\033[0m $*"; }
warn() { echo -e "\033[1;33m!!\033[0m $*"; }
die()  { echo -e "\033[1;31mFehler:\033[0m $*" >&2; exit 1; }

[[ -f docker-compose.yml && -d velocity/plugins ]] || die "Bitte im mcnet-Ordner ausführen (z. B. /opt/mcnet)."
# Port-Zeile ist z. B. "${BEDROCK_PORT:-19132}:19132/udp" – nur der Teil im Container zählt
grep -q ':19132/udp' docker-compose.yml || die "docker-compose.yml ist zu alt (UDP-Port 19132 fehlt) – sudo mcnet update --force"

API="https://download.geysermc.org/v2/projects"
for p in geyser floodgate; do
  case $p in
    geyser) file="Geyser-Velocity.jar" ;;
    floodgate) file="floodgate-velocity.jar" ;;
  esac
  info "Lade ${file} …"
  curl -fsSL -o "velocity/plugins/${file}.tmp" "${API}/${p}/versions/latest/builds/latest/downloads/velocity" \
    || die "Download von ${p} fehlgeschlagen."
  mv "velocity/plugins/${file}.tmp" "velocity/plugins/${file}"
done

# Geyser braucht etwas mehr Speicher im Proxy
if ! grep -q '^VELOCITY_MEMORY=' .env 2>/dev/null; then
  echo "VELOCITY_MEMORY=768m" >> .env
fi

info "Starte Velocity neu …"
docker compose up -d velocity >/dev/null
docker compose restart velocity >/dev/null

info "Warte auf Geysers Konfiguration …"
CFG=""
for _ in $(seq 90); do
  CFG="$(find velocity/server/plugins -maxdepth 2 -iname 'config.yml' -path '*eyser*' 2>/dev/null | head -n1)"
  [[ -n "$CFG" ]] && break
  sleep 2
done
[[ -n "$CFG" ]] || die "Geyser hat keine config.yml angelegt – Log prüfen: docker compose logs velocity | grep -i geyser"

if grep -Eq '^\s*auth-type:\s*floodgate' "$CFG"; then
  info "Geyser nutzt bereits Floodgate."
else
  sed -i -E 's/^(\s*auth-type:\s*)(online|offline)/\1floodgate/' "$CFG"
  grep -Eq '^\s*auth-type:\s*floodgate' "$CFG" || die "auth-type in ${CFG} nicht gefunden – bitte von Hand auf floodgate setzen."
  info "auth-type → floodgate, starte Velocity erneut …"
  docker compose restart velocity >/dev/null
fi

PORT="$(grep -E '^BEDROCK_PORT=' .env 2>/dev/null | cut -d= -f2 || true)"
if command -v ufw >/dev/null 2>&1 && ufw status 2>/dev/null | grep -q "Status: active"; then
  ufw allow "${PORT:-19132}/udp" >/dev/null && info "ufw: UDP ${PORT:-19132} geöffnet"
fi
echo
info "Fertig. Bedrock-Spieler verbinden sich mit deiner Adresse, Port ${PORT:-19132}."
warn "Falls du eine Hetzner-Firewall nutzt: UDP ${PORT:-19132} eingehend freigeben."
echo "    Whitelist: Bedrock-Namen mit Punkt eintragen, z. B. /mc whitelist add .Steve"
echo "    Update später: sudo mcnet bedrock"
