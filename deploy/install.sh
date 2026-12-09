#!/usr/bin/env bash
# mcnet – Installation/Update auf einem frischen oder bestehenden Debian/Ubuntu-Server.
# Aufruf (als root, im entpackten mcnet-Ordner):   ./install.sh <dein-Minecraft-Name>
set -euo pipefail

cd "$(dirname "$0")"
MCNET_DIR="$(pwd -P)"
ADMIN="${1:-}"

info() { printf '\033[1;36m==>\033[0m %s\n' "$*"; }
warn() { printf '\033[1;33m!!\033[0m  %s\n' "$*"; }
die()  { printf '\033[1;31mFEHLER:\033[0m %s\n' "$*" >&2; exit 1; }

[[ $EUID -eq 0 ]] || die "Bitte als root ausführen (sudo ./install.sh <name>)."
[[ -f velocity/plugins/mcnet-velocity.jar ]] || die "velocity/plugins/mcnet-velocity.jar fehlt."
[[ -f lobby/mcnet-lobby.jar ]] || die "lobby/mcnet-lobby.jar fehlt."

# --- Docker -------------------------------------------------------------------
if ! command -v docker >/dev/null 2>&1; then
  info "Docker ist nicht installiert – installiere über get.docker.com …"
  curl -fsSL https://get.docker.com | sh
fi
docker compose version >/dev/null 2>&1 || die "'docker compose' (v2) fehlt. Paket docker-compose-plugin installieren."
systemctl enable --now docker >/dev/null 2>&1 || true

# --- .env ---------------------------------------------------------------------
if [[ ! -f .env ]]; then
  if [[ -z "$ADMIN" ]]; then
    read -rp "Dein Minecraft-Name (Admin, darf Server erstellen): " ADMIN
  fi
  [[ -n "$ADMIN" ]] || die "Admin-Name fehlt."
  if command -v openssl >/dev/null 2>&1; then
    SECRET="$(openssl rand -hex 24)"
  else
    SECRET="$(head -c 24 /dev/urandom | od -An -tx1 | tr -d ' \n')"
  fi
  info "Lege .env an"
  cat > .env <<EOF
# --- mcnet ---
# Absoluter Pfad dieses Ordners auf dem Host (wird für Docker-Bind-Mounts gebraucht)
MCNET_DIR=${MCNET_DIR}
# Gemeinsames Geheimnis Velocity <-> Server. Nicht weitergeben.
MCNET_SECRET=${SECRET}
# Wer darf /mc create, stop, delete? Komma-getrennt, oder * für alle
MCNET_ADMINS=${ADMIN}
# Öffentlicher Port des Netzwerks
MC_PORT=25565
# Wie viele dynamische Server gleichzeitig laufen dürfen
MCNET_MAX_RUNNING=2
# Standard- und Maximal-RAM (Heap) pro Server
MCNET_DEFAULT_RAM=2G
MCNET_MAX_RAM=4G
# Leere Server nach so vielen Minuten schlafen legen (0 = nie)
MCNET_IDLE_MINUTES=10
TZ=Europe/Berlin
# Web-Dashboard: Adresse aus "tailscale serve --bg 8080" (wird bei /mc web angezeigt)
MCNET_WEB_URL=
# Live-Karte: öffentlicher Port (TCP, in der Firewall freigeben) und optional eine eigene Adresse
MAP_PORT=8100
MCNET_MAP_URL=
EOF
  chmod 600 .env
else
  info ".env existiert – wird beibehalten"
  grep -q "^MCNET_DIR=${MCNET_DIR}\$" .env || warn "MCNET_DIR in .env passt nicht zu ${MCNET_DIR} – bitte prüfen!"
fi

# shellcheck disable=SC1091
set -a; source .env; set +a

# --- Ordner & Lobby-Forwarding ------------------------------------------------
mkdir -p data/servers data/lobby/config data/lobby/plugins velocity/server velocity/plugins
cp lobby/mcnet-lobby.jar data/lobby/plugins/
if [[ ! -f data/lobby/config/paper-global.yml ]]; then
  info "Konfiguriere Velocity-Forwarding für die Lobby"
  cat > data/lobby/config/paper-global.yml <<EOF
proxies:
  velocity:
    enabled: true
    online-mode: true
    secret: '${MCNET_SECRET}'
EOF
fi
# Server-Container laufen als UID 1000
chown -R 1000:1000 data velocity/server

# --- ViaVersion/ViaBackwards (einmalig von GitHub) -------------------------------
for r in ViaVersion ViaBackwards; do
  if ! ls velocity/plugins/${r}*.jar >/dev/null 2>&1; then
    url=$(curl -fsSL "https://api.github.com/repos/ViaVersion/$r/releases/latest" \
          | grep -o 'https://[^"]*\.jar' | head -1 || true)
    if [[ -n "$url" ]] && curl -fsSL -o "velocity/plugins/$r.jar" "$url"; then
      info "$r geladen"
    else
      warn "$r konnte nicht geladen werden – Clients müssen dann exakt die Lobby-Version nutzen."
    fi
  fi
done

# --- Port-Check ---------------------------------------------------------------
if command -v ss >/dev/null 2>&1 && ss -ltnH "sport = :${MC_PORT}" | grep -q .; then
  if ! docker ps --format '{{.Names}}' | grep -qx mcnet-velocity; then
    warn "Port ${MC_PORT} ist schon belegt (läuft dort ein anderer Minecraft-Server?)."
    warn "Entweder den anderen Server stoppen oder MC_PORT in .env ändern (z. B. 25566)."
    read -rp "Trotzdem fortfahren? [j/N] " ok
    [[ "$ok" =~ ^[jJyY]$ ]] || exit 1
  fi
fi

# --- Start --------------------------------------------------------------------
info "Lade Images (beim ersten Mal ein paar Minuten) …"
docker compose pull
docker pull -q itzg/minecraft-server:java21 >/dev/null &   # häufigstes Image vorwärmen
docker compose up -d
wait || true

IP="$(curl -fsS4 --max-time 3 https://ifconfig.me 2>/dev/null || hostname -I | awk '{print $1}')"
echo
info "Fertig! Verbinde dich mit: ${IP}$( [[ "${MC_PORT}" != 25565 ]] && echo ":${MC_PORT}" )"
echo "    Logs:        docker compose logs -f velocity"
echo "    Im Spiel:    /mc help   ·   /mc create test paper"
echo "    Update:      neues mcnet-velocity.jar nach velocity/plugins, dann: docker compose restart velocity"
echo "    Dashboard:   tailscale serve --bg 8080   (danach im Spiel: /mc web)"
echo "    Live-Karte:  /mc livemap <server> on – Spieler finden sie mit /map (Port ${MAP_PORT:-8100})"
