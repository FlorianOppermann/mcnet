#!/usr/bin/env bash
# mcnet – install or update on Debian/Ubuntu.
#
#   ./install.sh [options] [admin-name]
#
# Usually started by get.sh (curl … | sudo bash). Can also be run by hand in an unpacked
# mcnet folder. Without options it asks a few questions and suggests sensible defaults.
#
# Options:
#   --admin NAME        Minecraft name(s) of the admin(s), comma-separated
#   --port N            public Minecraft port (default 25565)
#   --max-running N     how many game servers may run at the same time
#   --default-ram X     default heap per server (e.g. 2G)
#   --max-ram X         maximum heap per server (e.g. 4G)
#   --tz ZONE           time zone (e.g. Europe/Berlin)
#   --tailscale yes|no  set up Tailscale + dashboard (asked on first install)
#   --ufw yes|no        open the ports in ufw if it is active (asked)
#   --lang de|en        language of this script (default: from the system locale)
#   --yes               no questions, take the suggestions (needs --admin on first install)
#   --update            used by get.sh: restart the containers so new plugin jars are loaded
set -euo pipefail
# no interactive "restart services?" dialogs from apt/needrestart (Ubuntu)
export DEBIAN_FRONTEND=noninteractive NEEDRESTART_MODE=a

cd "$(dirname "$0")"
MCNET_DIR="$(pwd -P)"

# --- Language & output ------------------------------------------------------------
L=""
for a in "$@"; do [[ "${prev:-}" == "--lang" ]] && L="$a"; prev="$a"; done
if [[ -z "$L" ]]; then
  case "${LC_ALL:-${LC_MESSAGES:-${LANG:-}}}" in de*|*_DE*|*_AT*|*_CH*) L=de ;; *) L=en ;; esac
fi
t() { if [[ "$L" == de ]]; then printf '%s' "$1"; else printf '%s' "$2"; fi; }
info() { printf '\033[1;36m==>\033[0m %s\n' "$*"; }
warn() { printf '\033[1;33m!!\033[0m  %s\n' "$*"; }
die()  { printf '\033[1;31m%s\033[0m %s\n' "$(t FEHLER: ERROR:)" "$*" >&2; exit 1; }

# --- Options ----------------------------------------------------------------------
ADMIN="" PORT="" MAX_RUNNING="" DEFAULT_RAM="" MAX_RAM="" TZ_IN="" TAILSCALE="" UFW="" YES=0 UPDATE=0
while [[ $# -gt 0 ]]; do
  case "$1" in
    --admin) ADMIN="${2:-}"; shift 2 ;;
    --port) PORT="${2:-}"; shift 2 ;;
    --max-running) MAX_RUNNING="${2:-}"; shift 2 ;;
    --default-ram) DEFAULT_RAM="${2:-}"; shift 2 ;;
    --max-ram) MAX_RAM="${2:-}"; shift 2 ;;
    --tz) TZ_IN="${2:-}"; shift 2 ;;
    --tailscale) TAILSCALE="${2:-}"; shift 2 ;;
    --ufw) UFW="${2:-}"; shift 2 ;;
    --lang) shift 2 ;;
    --yes|-y) YES=1; shift ;;
    --update) UPDATE=1; shift ;;
    -h|--help) sed -n '2,22p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    -*) die "$(t "Unbekannte Option" "Unknown option"): $1" ;;
    *) ADMIN="$1"; shift ;;
  esac
done

# Questions go to the terminal even when this script is piped (curl … | bash).
TTY=""
if [[ $YES -eq 0 ]] && { true </dev/tty; } 2>/dev/null; then TTY=/dev/tty; fi
# ask <prompt> <default> → answer (or the default without a terminal)
ask() {
  local answer=""
  if [[ -n "$TTY" ]]; then
    printf '\033[1;35m?\033[0m  %s%s ' "$1" "${2:+ [$2]}" >"$TTY"
    IFS= read -r answer <"$TTY" || true
  fi
  printf '%s' "${answer:-$2}"
}
# yesno <prompt> <default y|n> → exit code 0 for yes
yesno() {
  local hint d="$2" a
  if [[ "$d" == y ]]; then hint="$(t J/n Y/n)"; else hint="$(t j/N y/N)"; fi
  [[ -z "$TTY" ]] && [[ "$d" == y ]] && return 0
  [[ -z "$TTY" ]] && return 1
  a="$(ask "$1" "$hint")"
  [[ "$a" == "$hint" ]] && a="$d"
  [[ "$a" =~ ^[jJyY] ]]
}

[[ $EUID -eq 0 ]] || die "$(t "Bitte als root ausführen (sudo ./install.sh)." "Please run as root (sudo ./install.sh).")"
[[ -f velocity/plugins/mcnet-velocity.jar ]] || die "velocity/plugins/mcnet-velocity.jar $(t fehlt. "is missing.")"
[[ -f lobby/mcnet-lobby.jar ]] || die "lobby/mcnet-lobby.jar $(t fehlt. "is missing.")"
VERSION="$(cat VERSION 2>/dev/null || echo "?")"

# Docker is there but without "docker compose" (e.g. Ubuntu's docker.io package): add the plugin
ensure_compose() {
  docker compose version >/dev/null 2>&1 && return 0
  info "$(t "'docker compose' fehlt – installiere das Compose-Plugin …" "'docker compose' is missing – installing the Compose plugin …")"
  if command -v apt-get >/dev/null 2>&1; then
    apt-get update -qq || true
    apt-get install -y -qq docker-compose-plugin >/dev/null 2>&1 \
      || apt-get install -y -qq docker-compose-v2 >/dev/null 2>&1 || true
  fi
  docker compose version >/dev/null 2>&1 || die "$(t "'docker compose' (v2) ließ sich nicht installieren. Bitte das Paket docker-compose-plugin oder docker-compose-v2 installieren und den Installer erneut starten." "'docker compose' (v2) could not be installed. Please install the docker-compose-plugin or docker-compose-v2 package and run the installer again.")"
}

# --- Docker -------------------------------------------------------------------------
if ! command -v docker >/dev/null 2>&1; then
  info "$(t "Docker fehlt – installiere über get.docker.com …" "Docker is missing – installing via get.docker.com …")"
  curl -fsSL https://get.docker.com | sh
fi
ensure_compose
systemctl enable --now docker >/dev/null 2>&1 || true

port_busy() { command -v ss >/dev/null 2>&1 && ss -ltnH "sport = :$1" 2>/dev/null | grep -q .; }
valid_ram() { [[ "$1" =~ ^[0-9]+[GgMm]$ ]]; }

# --- .env (first install) -------------------------------------------------------------
FRESH=0
if [[ ! -f .env ]]; then
  FRESH=1
  echo
  info "$(t "Ersteinrichtung von mcnet ${VERSION} in ${MCNET_DIR}" "Setting up mcnet ${VERSION} in ${MCNET_DIR}")"
  [[ -n "$TTY" ]] && echo "    $(t "Enter übernimmt den Vorschlag in [Klammern]." "Press Enter to accept the suggestion in [brackets].")"

  # Suggestions from the machine's RAM: keep ~2.5 GB for system, Velocity and lobby
  TOTAL_MB=$(awk '/^MemTotal:/ {print int($2/1024)}' /proc/meminfo 2>/dev/null || echo 4096)
  FREE_GB=$(( (TOTAL_MB - 2560) / 1024 )); (( FREE_GB < 2 )) && FREE_GB=2
  S_MAX_RAM=$(( FREE_GB * 8 / 10 )); (( S_MAX_RAM < 2 )) && S_MAX_RAM=2; (( S_MAX_RAM > 8 )) && S_MAX_RAM=8
  S_RUNNING=$(( FREE_GB / 2 )); (( S_RUNNING < 1 )) && S_RUNNING=1; (( S_RUNNING > 6 )) && S_RUNNING=6
  S_PORT=25565; port_busy 25565 && S_PORT=25566
  S_TZ="$(timedatectl show -p Timezone --value 2>/dev/null || cat /etc/timezone 2>/dev/null || true)"
  [[ -z "$S_TZ" || "$S_TZ" == "Etc/UTC" || "$S_TZ" == "UTC" ]] && S_TZ="$( [[ $L == de ]] && echo Europe/Berlin || echo UTC )"

  while true; do
    [[ -n "$ADMIN" ]] || ADMIN="$(ask "$(t "Dein Minecraft-Name (Admin):" "Your Minecraft name (admin):")" "")"
    [[ "$ADMIN" =~ ^(\*|[A-Za-z0-9_.]{3,17}(,[A-Za-z0-9_.]{3,17})*)$ ]] && break
    [[ -z "$TTY" ]] && die "$(t "Admin-Name fehlt oder ist ungültig – --admin <Name> angeben." "Admin name missing or invalid – pass --admin <name>.")"
    warn "$(t "Bitte einen gültigen Minecraft-Namen eingeben (3–16 Zeichen: A–Z, 0–9, _)." "Please enter a valid Minecraft name (3–16 characters: A–Z, 0–9, _).")"
    ADMIN=""
  done
  [[ -n "$PORT" ]] || PORT="$(ask "$(t "Öffentlicher Minecraft-Port" "Public Minecraft port")" "$S_PORT")"
  [[ "$PORT" =~ ^[0-9]{2,5}$ ]] || die "$(t "Ungültiger Port" "Invalid port"): $PORT"
  if [[ "$PORT" == 25565 ]] && port_busy 25565; then
    warn "$(t "Port 25565 ist schon belegt (läuft dort ein anderer Minecraft-Server?)." "Port 25565 is already in use (is another Minecraft server running?).")"
  fi
  echo "    $(t "Arbeitsspeicher: ${TOTAL_MB} MB erkannt." "Memory: ${TOTAL_MB} MB detected.")"
  [[ -n "$MAX_RAM" ]] || MAX_RAM="$(ask "$(t "Höchster RAM pro Server" "Maximum RAM per server")" "${S_MAX_RAM}G")"
  valid_ram "$MAX_RAM" || die "$(t "Ungültiger Wert" "Invalid value"): $MAX_RAM"
  [[ -n "$DEFAULT_RAM" ]] || DEFAULT_RAM="2G"
  valid_ram "$DEFAULT_RAM" || die "$(t "Ungültiger Wert" "Invalid value"): $DEFAULT_RAM"
  [[ -n "$MAX_RUNNING" ]] || MAX_RUNNING="$(ask "$(t "Wie viele Server dürfen gleichzeitig laufen?" "How many servers may run at the same time?")" "$S_RUNNING")"
  [[ "$MAX_RUNNING" =~ ^[0-9]{1,2}$ ]] || die "$(t "Ungültiger Wert" "Invalid value"): $MAX_RUNNING"
  [[ -n "$TZ_IN" ]] || TZ_IN="$(ask "$(t "Zeitzone" "Time zone")" "$S_TZ")"

  if command -v openssl >/dev/null 2>&1; then SECRET="$(openssl rand -hex 24)"
  else SECRET="$(head -c 24 /dev/urandom | od -An -tx1 | tr -d ' \n')"; fi

  info "$(t "Lege .env an" "Writing .env")"
  cat > .env <<EOF
# --- mcnet ---
# Absolute path of this folder on the host (needed for Docker bind mounts)
MCNET_DIR=${MCNET_DIR}
# Shared secret Velocity <-> servers. Never share it.
MCNET_SECRET=${SECRET}
# Who may /mc create, stop, delete? Comma-separated, or * for everyone
MCNET_ADMINS=${ADMIN}
# Public port of the network
MC_PORT=${PORT}
# How many game servers may run at the same time
MCNET_MAX_RUNNING=${MAX_RUNNING}
# Default and maximum RAM (heap) per server
MCNET_DEFAULT_RAM=${DEFAULT_RAM}
MCNET_MAX_RAM=${MAX_RAM}
# Put empty servers to sleep after this many minutes (0 = never)
MCNET_IDLE_MINUTES=10
TZ=${TZ_IN}
# Web dashboard: address from "tailscale serve --bg 8080" (shown by /mc web) – "mcnet dashboard" sets it
MCNET_WEB_URL=
# Live map: public TCP port (open it in the firewall) and optionally an own address
MAP_PORT=8100
MCNET_MAP_URL=
EOF
  chmod 600 .env
else
  info "$(t ".env vorhanden – Einstellungen bleiben erhalten" ".env found – keeping your settings")"
  grep -q "^MCNET_DIR=${MCNET_DIR}\$" .env || warn "$(t "MCNET_DIR in .env passt nicht zu ${MCNET_DIR} – bitte prüfen!" "MCNET_DIR in .env does not match ${MCNET_DIR} – please check!")"
fi

# shellcheck disable=SC1091
set -a; source .env; set +a

# --- Folders & lobby forwarding -------------------------------------------------------
mkdir -p data/servers data/lobby/config data/lobby/plugins velocity/server velocity/plugins
cp lobby/mcnet-lobby.jar data/lobby/plugins/
if [[ ! -f data/lobby/config/paper-global.yml ]]; then
  info "$(t "Konfiguriere Velocity-Forwarding für die Lobby" "Configuring Velocity forwarding for the lobby")"
  cat > data/lobby/config/paper-global.yml <<EOF
proxies:
  velocity:
    enabled: true
    online-mode: true
    secret: '${MCNET_SECRET}'
EOF
fi
chown -R 1000:1000 data velocity/server   # game containers run as UID 1000

# --- Geyser needs a bit more proxy memory (compose default is 512m since 0.17) -------------
if ls velocity/plugins/Geyser*.jar >/dev/null 2>&1 && ! grep -q '^VELOCITY_MEMORY=' .env; then
  echo "VELOCITY_MEMORY=768m" >> .env
fi

# --- ViaVersion/ViaBackwards (on updates fetched again for new Minecraft versions) ----
for r in ViaVersion ViaBackwards; do
  if [[ $UPDATE -eq 1 ]] || ! ls velocity/plugins/${r}*.jar >/dev/null 2>&1; then
    url=$(curl -fsSL "https://api.github.com/repos/ViaVersion/$r/releases/latest" \
          | grep -o 'https://[^"]*\.jar' | head -1 || true)
    if [[ -n "$url" ]] && curl -fsSL -o "velocity/plugins/$r.jar.tmp" "$url"; then
      rm -f velocity/plugins/${r}-*.jar
      # Velocity kopiert plugins/ nach server/plugins, löscht dort aber nichts – alte Kopien
      # (z. B. ViaVersion-5.12.3.jar) würden sonst statt der neuen Version geladen
      rm -f velocity/server/plugins/${r}*.jar
      mv "velocity/plugins/$r.jar.tmp" "velocity/plugins/$r.jar"
      info "$r $(t aktualisiert updated)"
    else
      rm -f "velocity/plugins/$r.jar.tmp"
      warn "$(t "$r konnte nicht geladen werden – Clients brauchen dann genau die Lobby-Version." "$r could not be downloaded – clients then need exactly the lobby version.")"
    fi
  fi
done

# --- Port check -----------------------------------------------------------------------
if port_busy "${MC_PORT}" && ! docker ps --format '{{.Names}}' | grep -qx mcnet-velocity; then
  warn "$(t "Port ${MC_PORT} ist schon belegt. Den anderen Dienst stoppen oder MC_PORT in .env ändern." "Port ${MC_PORT} is already in use. Stop the other service or change MC_PORT in .env.")"
  yesno "$(t "Trotzdem fortfahren?" "Continue anyway?")" n || exit 1
fi

# --- ufw --------------------------------------------------------------------------------
if command -v ufw >/dev/null 2>&1 && ufw status 2>/dev/null | grep -q "Status: active"; then
  open=0
  if [[ "$UFW" == yes ]]; then open=1
  elif [[ -z "$UFW" && $FRESH -eq 1 ]] && yesno "$(t "ufw ist aktiv – Ports ${MC_PORT}/tcp und ${MAP_PORT:-8100}/tcp (Karte) öffnen?" "ufw is active – open ports ${MC_PORT}/tcp and ${MAP_PORT:-8100}/tcp (map)?")" y; then open=1; fi
  if [[ $open -eq 1 ]]; then
    ufw allow "${MC_PORT}/tcp" >/dev/null && ufw allow "${MAP_PORT:-8100}/tcp" >/dev/null
    ls velocity/plugins/Geyser*.jar >/dev/null 2>&1 && ufw allow "${BEDROCK_PORT:-19132}/udp" >/dev/null
    info "$(t "ufw: Ports geöffnet" "ufw: ports opened")"
  fi
fi

# --- mcnet command --------------------------------------------------------------------
if [[ -f mcnet ]]; then
  install -m 755 mcnet /usr/local/bin/mcnet
  printf 'MCNET_DIR=%s\nMCNET_LANG=%s\n' "$MCNET_DIR" "$L" > /etc/mcnet.conf
fi

# --- Start ----------------------------------------------------------------------------
info "$(t "Lade Images (beim ersten Mal ein paar Minuten) …" "Pulling images (a few minutes the first time) …")"
docker compose pull -q
docker pull -q itzg/minecraft-server:java21 >/dev/null 2>&1 &   # warm up the most common image
docker compose up -d
if [[ $UPDATE -eq 1 ]]; then
  info "$(t "Starte Velocity und Lobby neu, damit die neuen Plugins geladen werden …" "Restarting Velocity and the lobby to load the new plugins …")"
  docker compose restart lobby velocity >/dev/null
fi
wait || true


# --- Swap (zram) ------------------------------------------------------------------------
if [[ -x /usr/local/bin/mcnet ]] && ! systemd-detect-virt -cq 2>/dev/null \
    && ! swapon --show=NAME --noheadings 2>/dev/null | grep -q .; then
  if [[ $FRESH -eq 1 ]] && yesno "$(t "Komprimierten Swap (zram) einrichten? Fängt RAM-Spitzen ab, statt dass ein Server abstürzt." "Set up compressed swap (zram)? Absorbs RAM peaks instead of a server crashing.")" y; then
    /usr/local/bin/mcnet zram on || warn "$(t "zram später mit: sudo mcnet zram on" "Set up zram later with: sudo mcnet zram on")"
  else
    warn "$(t "Kein Swap aktiv – Tipp: sudo mcnet zram on" "No swap active – tip: sudo mcnet zram on")"
  fi
fi

# --- Tailscale + dashboard ----------------------------------------------------------------
if [[ -z "${MCNET_WEB_URL:-}" && -x /usr/local/bin/mcnet ]]; then
  if [[ "$TAILSCALE" == yes ]] || { [[ -z "$TAILSCALE" && $FRESH -eq 1 ]] && yesno "$(t "Web-Dashboard über Tailscale einrichten (privat, nur für deine Geräte)?" "Set up the web dashboard via Tailscale (private, only your devices)?")" y; }; then
    /usr/local/bin/mcnet dashboard || warn "$(t "Dashboard später mit: mcnet dashboard" "Set up the dashboard later with: mcnet dashboard")"
    set -a; source .env; set +a
  fi
fi

# --- Summary ------------------------------------------------------------------------------
IP="$(curl -fsS4 --max-time 3 https://ifconfig.me 2>/dev/null || hostname -I | awk '{print $1}')"
P=""
[[ "${MC_PORT}" != 25565 ]] && P=":${MC_PORT}"
echo
if [[ $UPDATE -eq 1 ]]; then
  info "$(t "mcnet ${VERSION} ist eingespielt." "mcnet ${VERSION} is installed.")"
else
  info "$(t "Fertig! Verbinde dich mit: ${IP}${P}" "Done! Connect to: ${IP}${P}")"
  echo "    $(t "Im Spiel:" "In game:")     /mc help   ·   /mc create test paper"
fi
echo "    mcnet status   ·   mcnet logs   ·   mcnet update   ·   mcnet help"
if [[ -n "${MCNET_WEB_URL:-}" ]]; then
  echo "    Dashboard:    ${MCNET_WEB_URL}   ($(t "Code im Spiel mit /mc web" "get a code in game with /mc web"))"
else
  echo "    Dashboard:    mcnet dashboard"
fi
if [[ $FRESH -eq 1 ]]; then
  warn "$(t "Cloud-Firewall (z. B. Hetzner): TCP ${MC_PORT} und TCP ${MAP_PORT:-8100} (Live-Karte) eingehend freigeben." "Cloud firewall (e.g. Hetzner): allow inbound TCP ${MC_PORT} and TCP ${MAP_PORT:-8100} (live map).")"
fi
