#!/usr/bin/env bash
# mcnet-Knoten einrichten (z. B. Debian-LXC im Proxmox-Homelab).
# Installiert Docker + Tailscale und gibt dem Hetzner-Server über Tailscale Zugriff auf Docker.
#
#   bash node-install.sh [name] [max-ram]      z. B.  bash node-install.sh homelab 8G
#
# Am Ende stehen die Zeilen für nodes.properties auf dem Hetzner-Server.
set -euo pipefail

NAME="${1:-homelab}"
MAXRAM="${2:-6G}"
DIR=/opt/mcnet-node
PORTS="25600-25699"

info() { echo -e "\033[1;32m==>\033[0m $*"; }
warn() { echo -e "\033[1;33m!!\033[0m $*"; }
die()  { echo -e "\033[1;31mFehler:\033[0m $*" >&2; exit 1; }

[[ $EUID -eq 0 ]] || die "Bitte als root ausführen."
[[ "$NAME" =~ ^[a-z][a-z0-9-]{0,15}$ ]] || die "Name nur a-z, 0-9, - (z. B. homelab)."
[[ "$MAXRAM" =~ ^[0-9]+[GgMm]$ ]] || die "max-ram z. B. 8G"

# --- LXC-Voraussetzungen ---------------------------------------------------------
if [[ ! -c /dev/net/tun ]]; then
  die "/dev/net/tun fehlt (für Tailscale). Auf dem Proxmox-Host in /etc/pve/lxc/<ID>.conf ergänzen:
    lxc.cgroup2.devices.allow: c 10:200 rwm
    lxc.mount.entry: /dev/net/tun dev/net/tun none bind,create=file
  und unter Optionen → Features 'nesting' und 'keyctl' aktivieren. Dann den Container neu starten."
fi

# --- Docker ----------------------------------------------------------------------
if ! command -v docker >/dev/null 2>&1; then
  info "Installiere Docker …"
  apt-get update -qq && apt-get install -y -qq curl ca-certificates >/dev/null
  curl -fsSL https://get.docker.com | sh
fi
docker info >/dev/null 2>&1 || die "Docker läuft nicht. Im LXC 'nesting' und 'keyctl' aktivieren und neu starten."

# --- Tailscale -------------------------------------------------------------------
if ! command -v tailscale >/dev/null 2>&1; then
  info "Installiere Tailscale …"
  curl -fsSL https://tailscale.com/install.sh | sh
fi
if ! tailscale ip -4 >/dev/null 2>&1; then
  info "Tailscale anmelden (Link im Browser öffnen) …"
  tailscale up --hostname "mcnet-${NAME}"
fi
TSIP="$(tailscale ip -4 | head -n1)"
[[ -n "$TSIP" ]] || die "Keine Tailscale-IP gefunden."
info "Tailscale-IP: ${TSIP}"

# Docker erst starten, wenn Tailscale seine IP hat – sonst können Ports nicht an sie gebunden werden
mkdir -p /etc/systemd/system/docker.service.d
cat > /etc/systemd/system/docker.service.d/mcnet-tailscale.conf <<CONF
[Unit]
After=tailscaled.service
Wants=tailscaled.service
[Service]
ExecStartPre=/bin/sh -c 'for i in \$(seq 60); do tailscale ip -4 >/dev/null 2>&1 && exit 0; sleep 1; done; exit 0'
CONF
systemctl daemon-reload

# --- Docker-API nur über Tailscale -----------------------------------------------
mkdir -p "$DIR/servers"
chown 1000:1000 "$DIR/servers"
cat > "$DIR/docker-compose.yml" <<YML
# mcnet-Knoten "${NAME}": Docker-API für den Hetzner-Server, nur auf der Tailscale-IP
name: mcnet-node
services:
  docker-proxy:
    image: tecnativa/docker-socket-proxy:latest
    container_name: mcnet-node-proxy
    restart: unless-stopped
    environment:
      CONTAINERS: 1
      IMAGES: 1
      POST: 1
      INFO: 1
    ports:
      - "${TSIP}:2375:2375"
    volumes:
      - /var/run/docker.sock:/var/run/docker.sock:ro
YML
info "Starte Docker-Proxy …"
docker compose -f "$DIR/docker-compose.yml" up -d
info "Lade Images vor (dauert beim ersten Mal etwas) …"
docker pull -q alpine:3 >/dev/null
docker pull -q itzg/minecraft-server:java21 >/dev/null || true

echo
info "Fertig. Auf dem HETZNER-Server in /opt/mcnet/velocity/server/plugins/mcnet/nodes.properties eintragen:"
echo
echo "${NAME}.docker=http://${TSIP}:2375"
echo "${NAME}.address=${TSIP}"
echo "${NAME}.dir=${DIR}/servers"
echo "${NAME}.maxram=${MAXRAM}"
echo "${NAME}.ports=${PORTS}"
echo
echo "Dann im Spiel: /mc nodes reload   ·   Server anlegen: /mc create <name> <typ> … node=${NAME}"
warn "Die Docker-API ist für alle Geräte in deinem Tailnet erreichbar. Empfohlen: per Tailscale-ACL"
warn "nur dem Hetzner-Server Zugriff auf ${TSIP}:2375 und ${PORTS} geben (siehe README)."
