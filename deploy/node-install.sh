#!/usr/bin/env bash
# mcnet node – an extra machine (e.g. a Debian LXC in a Proxmox homelab) that runs game servers
# for an existing mcnet main server. Installs Docker + Tailscale and exposes the Docker API
# only on the Tailscale IP. Usually started by get.sh; at the end it prints a pairing code for
#   sudo mcnet node add <code>        (on the main server)
#
#   bash node-install.sh [options]
#     --name NAME          node name (a-z, 0-9, -), default homelab
#     --max-ram X          RAM budget mcnet may use here, e.g. 8G
#     --ports A-B          port range for game servers, default 25600-25699
#     --proxmox yes|no     set up power control through Proxmox (asked when running in an LXC/VM)
#     --lang de|en         language (default: system locale)
#     --yes                no questions, take the suggestions
#     --update             used by get.sh on updates
set -euo pipefail
# no interactive "restart services?" dialogs from apt/needrestart (Ubuntu)
export DEBIAN_FRONTEND=noninteractive NEEDRESTART_MODE=a

cd "$(dirname "$0")"
DIR="$(pwd -P)"
CONF="$DIR/node.conf"

L=""
for a in "$@"; do [[ "${prev:-}" == "--lang" ]] && L="$a"; prev="$a"; done
if [[ -z "$L" ]]; then
  case "${LC_ALL:-${LC_MESSAGES:-${LANG:-}}}" in de*|*_DE*|*_AT*|*_CH*) L=de ;; *) L=en ;; esac
fi
t() { if [[ "$L" == de ]]; then printf '%s' "$1"; else printf '%s' "$2"; fi; }
info() { printf '\033[1;36m==>\033[0m %s\n' "$*"; }
warn() { printf '\033[1;33m!!\033[0m  %s\n' "$*"; }
die()  { printf '\033[1;31m%s\033[0m %s\n' "$(t FEHLER: ERROR:)" "$*" >&2; exit 1; }

NAME="" MAXRAM="" PORTS="" PROXMOX="" YES=0 UPDATE=0
PVE_NODE="" PVE_IP="" PVE_TYPE="" PVE_VMID="" PVE_TOKEN="" PVE_FP=""
HAD_CONF=0
# shellcheck disable=SC1090
[[ -f "$CONF" ]] && { source "$CONF"; HAD_CONF=1; }
POS=()
while [[ $# -gt 0 ]]; do
  case "$1" in
    --name) NAME="${2:-}"; shift 2 ;;
    --max-ram) MAXRAM="${2:-}"; shift 2 ;;
    --ports) PORTS="${2:-}"; shift 2 ;;
    --proxmox) PROXMOX="${2:-}"; shift 2 ;;
    --lang) shift 2 ;;
    --yes|-y) YES=1; shift ;;
    --update) UPDATE=1; shift ;;
    -h|--help) sed -n '2,16p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    -*) die "$(t "Unbekannte Option" "Unknown option"): $1" ;;
    *) POS+=("$1"); shift ;;
  esac
done
# old call style: node-install.sh <name> <max-ram>
[[ -z "$NAME" && ${#POS[@]} -ge 1 ]] && NAME="${POS[0]}"
[[ -z "$MAXRAM" && ${#POS[@]} -ge 2 ]] && MAXRAM="${POS[1]}"

TTY=""
if [[ $YES -eq 0 ]] && { true </dev/tty; } 2>/dev/null; then TTY=/dev/tty; fi
ask() {
  local answer=""
  if [[ -n "$TTY" ]]; then
    printf '\033[1;35m?\033[0m  %s%s ' "$1" "${2:+ [$2]}" >"$TTY"
    IFS= read -r answer <"$TTY" || true
  fi
  printf '%s' "${answer:-$2}"
}
yesno() {
  local hint d="$2" a
  if [[ "$d" == y ]]; then hint="$(t J/n Y/n)"; else hint="$(t j/N y/N)"; fi
  [[ -z "$TTY" ]] && [[ "$d" == y ]] && return 0
  [[ -z "$TTY" ]] && return 1
  a="$(ask "$1" "$hint")"
  [[ "$a" == "$hint" ]] && a="$d"
  [[ "$a" =~ ^[jJyY] ]]
}

[[ $EUID -eq 0 ]] || die "$(t "Bitte als root ausführen." "Please run as root.")"
VERSION="$(cat VERSION 2>/dev/null || echo "?")"
VIRT="$(systemd-detect-virt 2>/dev/null || echo none)"
# Proxmox runs guests as LXC or as QEMU VMs; cloud servers (Hetzner, …) are KVM too but no Proxmox
VENDOR="$(cat /sys/class/dmi/id/sys_vendor 2>/dev/null || true)"
MAYBE_PVE=0
if [[ "$VIRT" == lxc ]]; then MAYBE_PVE=1
elif [[ "$VIRT" == kvm && "$VENDOR" =~ ^(QEMU|Proxmox) ]]; then MAYBE_PVE=1; fi

# --- Questions ------------------------------------------------------------------------
echo
if [[ $UPDATE -eq 1 && -f "$CONF" ]]; then
  info "$(t "Aktualisiere Knoten ${NAME} auf mcnet ${VERSION}" "Updating node ${NAME} to mcnet ${VERSION}")"
else
  info "$(t "Richte einen mcnet-Knoten ein (mcnet ${VERSION}, ${DIR})" "Setting up an mcnet node (mcnet ${VERSION}, ${DIR})")"
  [[ -n "$TTY" ]] && echo "    $(t "Enter übernimmt den Vorschlag in [Klammern]." "Press Enter to accept the suggestion in [brackets].")"
fi
while true; do
  [[ -n "$NAME" ]] || NAME="$(ask "$(t "Name des Knotens" "Node name")" "homelab")"
  [[ "$NAME" =~ ^[a-z][a-z0-9-]{0,15}$ && "$NAME" != local ]] && break
  [[ -z "$TTY" ]] && die "$(t "Name nur a-z, 0-9, - (z. B. homelab)." "Name: a-z, 0-9, - only (e.g. homelab).")"
  warn "$(t "Nur Kleinbuchstaben, Ziffern und -, z. B. homelab." "Lowercase letters, digits and - only, e.g. homelab.")"
  NAME=""
done
TOTAL_MB=$(awk '/^MemTotal:/ {print int($2/1024)}' /proc/meminfo 2>/dev/null || echo 4096)
S_RAM=$(( (TOTAL_MB - 1024) / 1024 )); (( S_RAM < 2 )) && S_RAM=2
if [[ -z "$MAXRAM" ]]; then
  echo "    $(t "Arbeitsspeicher: ${TOTAL_MB} MB erkannt." "Memory: ${TOTAL_MB} MB detected.")"
  MAXRAM="$(ask "$(t "Wie viel RAM darf mcnet hier für Server nutzen?" "How much RAM may mcnet use for servers here?")" "${S_RAM}G")"
fi
[[ "$MAXRAM" =~ ^[0-9]+[GgMm]$ ]] || die "$(t "RAM z. B. 8G" "RAM e.g. 8G")"
if (( TOTAL_MB < 3500 )); then
  warn "$(t "Nur ${TOTAL_MB} MB RAM: Hier passt höchstens ein kleiner Server (Minecraft braucht etwa 0,5 GB mehr als seinen Heap)." "Only ${TOTAL_MB} MB RAM: at most one small server fits here (Minecraft needs about 0.5 GB on top of its heap).")"
fi
PORTS="${PORTS:-25600-25699}"
[[ "$PORTS" =~ ^[0-9]{4,5}-[0-9]{4,5}$ ]] || die "$(t "Ports z. B. 25600-25699" "Ports e.g. 25600-25699")"

# --- LXC prerequisites ------------------------------------------------------------------
if [[ ! -c /dev/net/tun ]]; then
  die "$(t "/dev/net/tun fehlt (für Tailscale). Auf dem Proxmox-Host in /etc/pve/lxc/<ID>.conf ergänzen:" "/dev/net/tun is missing (needed by Tailscale). On the Proxmox host add to /etc/pve/lxc/<ID>.conf:")
    lxc.cgroup2.devices.allow: c 10:200 rwm
    lxc.mount.entry: /dev/net/tun dev/net/tun none bind,create=file
  $(t "und unter Optionen → Features 'nesting' und 'keyctl' aktivieren. Dann den Container neu starten." "and enable 'nesting' and 'keyctl' under Options → Features. Then restart the container.")"
fi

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

# --- Docker -------------------------------------------------------------------------------
if ! command -v docker >/dev/null 2>&1; then
  info "$(t "Installiere Docker …" "Installing Docker …")"
  if command -v apt-get >/dev/null 2>&1; then
    apt-get update -qq && DEBIAN_FRONTEND=noninteractive apt-get install -y -qq curl ca-certificates >/dev/null
  fi
  curl -fsSL https://get.docker.com | sh
fi
ensure_compose
docker info >/dev/null 2>&1 || die "$(t "Docker läuft nicht. Im LXC 'nesting' und 'keyctl' aktivieren und neu starten." "Docker is not running. Enable 'nesting' and 'keyctl' for the LXC and restart it.")"

# --- Tailscale ------------------------------------------------------------------------------
if ! command -v tailscale >/dev/null 2>&1; then
  info "$(t "Installiere Tailscale …" "Installing Tailscale …")"
  curl -fsSL https://tailscale.com/install.sh | sh
fi
if ! tailscale ip -4 >/dev/null 2>&1; then
  info "$(t "Tailscale anmelden – den Link gleich im Browser öffnen …" "Log in to Tailscale – open the link shown below …")"
  tailscale up --hostname "mcnet-${NAME}"
fi
TSIP="$(tailscale ip -4 | head -n1)"
[[ -n "$TSIP" ]] || die "$(t "Keine Tailscale-IP gefunden." "No Tailscale IP found.")"
info "Tailscale-IP: ${TSIP}"

# Start Docker only once Tailscale has its IP – otherwise ports cannot bind to it
mkdir -p /etc/systemd/system/docker.service.d
cat > /etc/systemd/system/docker.service.d/mcnet-tailscale.conf <<CONF
[Unit]
After=tailscaled.service
Wants=tailscaled.service
[Service]
ExecStartPre=/bin/sh -c 'for i in \$(seq 60); do tailscale ip -4 >/dev/null 2>&1 && exit 0; sleep 1; done; exit 0'
CONF
systemctl daemon-reload

# --- Docker API on the Tailscale IP only ------------------------------------------------------
mkdir -p "$DIR/servers"
chown 1000:1000 "$DIR/servers"
cat > "$DIR/docker-compose.yml" <<YML
# mcnet node "${NAME}": Docker API for the main server, only on the Tailscale IP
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
info "$(t "Starte Docker-Proxy …" "Starting the Docker proxy …")"
docker compose -f "$DIR/docker-compose.yml" pull -q
docker compose -f "$DIR/docker-compose.yml" up -d
info "$(t "Lade Images vor (dauert beim ersten Mal etwas) …" "Pre-pulling images (takes a while the first time) …")"
docker pull -q alpine:3 >/dev/null
docker pull -q itzg/minecraft-server:java21 >/dev/null || true

# --- Proxmox power control ---------------------------------------------------------------------
if [[ -z "$PVE_TOKEN" && "$PROXMOX" != no ]] && [[ $MAYBE_PVE -eq 1 || "$PROXMOX" == yes ]]; then
  PVE_DEFAULT=n
  [[ "$VIRT" == lxc ]] && PVE_DEFAULT=y
  if [[ "$PROXMOX" == yes ]] || { [[ $UPDATE -eq 0 || $HAD_CONF -eq 0 ]] && yesno "$(t "Läuft dieser Rechner in Proxmox? Dann kann mcnet ihn bei Bedarf hoch- und herunterfahren. Einrichten?" "Is this machine running in Proxmox? Then mcnet can power it on and off on demand. Set it up?")" "$PVE_DEFAULT"; }; then
    if [[ "$VIRT" == kvm ]]; then LIST="qm list | awk -v h=\"\$H\" 'NR>1 && \$2==h {print \$1}'"; TYPE=qemu
    else LIST="pct list | awk -v h=\"\$H\" 'NR>1 && \$NF==h {print \$1}'"; TYPE=lxc; fi
    echo
    echo "$(t "1) Öffne die Shell des Proxmox-Hosts (Web-Oberfläche → Rechenzentrum → <Host> → Shell) und füge diesen Block ein:" "1) Open the shell of the Proxmox host (web UI → Datacenter → <host> → Shell) and paste this block:")"
    echo
    cat <<PVE
H=$(hostname); VMID=\${VMID:-\$($LIST)}; [ -n "\$VMID" ] || echo "$(t "FEHLER:" "ERROR:") $(t "Container/VM \$H nicht gefunden – vorher VMID=<ID> setzen" "Container/VM \$H not found – set VMID=<ID> first")"
pveum user token remove root@pam mcnet-${NAME} >/dev/null 2>&1
T=\$(pveum user token add root@pam mcnet-${NAME} --privsep 1 --output-format json | sed -n 's/.*"value" *: *"\([^"]*\)".*/\1/p')
pveum acl modify /vms/\$VMID --tokens 'root@pam!mcnet-${NAME}' --roles PVEVMUser
FP=\$(openssl x509 -noout -fingerprint -sha256 -in /etc/pve/local/pveproxy-ssl.pem 2>/dev/null || openssl x509 -noout -fingerprint -sha256 -in /etc/pve/local/pve-ssl.pem)
echo "MCNET-PVE|\$(hostname)|\$(hostname -I | awk '{print \$1}')|${TYPE}|\$VMID|\$T|\${FP#*=}"
PVE
    echo
    echo "$(t "2) Die letzte Zeile, die mit MCNET-PVE beginnt, hier einfügen (leer lassen = überspringen):" "2) Paste the last line starting with MCNET-PVE here (leave empty to skip):")"
    while true; do
      line="$(ask "MCNET-PVE|…" "")"
      [[ -z "$line" ]] && { warn "$(t "Proxmox-Steuerung übersprungen – später: sudo mcnet update --force --proxmox yes" "Proxmox control skipped – later: sudo mcnet update --force --proxmox yes")"; break; }
      IFS='|' read -r tag pnode pip ptype pvmid ptoken pfp <<<"$line"
      if [[ "$tag" == MCNET-PVE && "$pnode" =~ ^[A-Za-z0-9.-]+$ && "$pip" =~ ^[0-9.]+$ && "$ptype" =~ ^(lxc|qemu)$ \
            && "$pvmid" =~ ^[0-9]+$ && "$ptoken" =~ ^[0-9a-fA-F-]{36}$ && "$pfp" =~ ^[0-9A-Fa-f:]{60,}$ ]]; then
        PVE_NODE="$pnode" PVE_IP="$pip" PVE_TYPE="$ptype" PVE_VMID="$pvmid" PVE_TOKEN="$ptoken" PVE_FP="$pfp"
        info "$(t "Proxmox: ${PVE_TYPE} ${PVE_VMID} auf ${PVE_NODE} (${PVE_IP})" "Proxmox: ${PVE_TYPE} ${PVE_VMID} on ${PVE_NODE} (${PVE_IP})")"
        break
      fi
      warn "$(t "Die Zeile passt nicht – bitte die komplette MCNET-PVE-Zeile einfügen." "That line does not match – please paste the complete MCNET-PVE line.")"
    done
  fi
fi

# --- Save, mcnet command, pairing code -----------------------------------------------------------
umask 077
cat > "$CONF" <<EOF
NAME=${NAME}
MAXRAM=${MAXRAM}
PORTS=${PORTS}
PVE_NODE=${PVE_NODE}
PVE_IP=${PVE_IP}
PVE_TYPE=${PVE_TYPE}
PVE_VMID=${PVE_VMID}
PVE_TOKEN=${PVE_TOKEN}
PVE_FP=${PVE_FP}
EOF
umask 022
if [[ -f mcnet ]]; then
  install -m 755 mcnet /usr/local/bin/mcnet
  printf 'MCNET_DIR=%s\nMCNET_ROLE=node\nMCNET_LANG=%s\n' "$DIR" "$L" > /etc/mcnet.conf
fi


# --- Swap (zram) ------------------------------------------------------------------------
if [[ -x /usr/local/bin/mcnet ]] && ! systemd-detect-virt -cq 2>/dev/null \
    && ! swapon --show=NAME --noheadings 2>/dev/null | grep -q .; then
  if [[ $UPDATE -eq 0 ]] && yesno "$(t "Komprimierten Swap (zram) einrichten? Fängt RAM-Spitzen ab, statt dass ein Server abstürzt." "Set up compressed swap (zram)? Absorbs RAM peaks instead of a server crashing.")" y; then
    /usr/local/bin/mcnet zram on || warn "$(t "zram später mit: sudo mcnet zram on" "Set up zram later with: sudo mcnet zram on")"
  else
    warn "$(t "Kein Swap aktiv – Tipp: sudo mcnet zram on" "No swap active – tip: sudo mcnet zram on")"
  fi
fi

echo
info "$(t "Knoten ${NAME} ist bereit." "Node ${NAME} is ready.")"
if [[ $UPDATE -eq 0 || $HAD_CONF -eq 0 ]]; then
  echo
  echo "$(t "Auf dem HAUPTSERVER ausführen (Tailscale muss dort laufen – macht der Befehl sonst selbst):" "Run on the MAIN SERVER (it needs Tailscale – the command sets it up otherwise):")"
  echo
  echo "  sudo mcnet node add $(/usr/local/bin/mcnet node code --raw)"
  echo
  echo "$(t "Code später erneut anzeigen: mcnet node code" "Show the code again later: mcnet node code")"
  [[ -n "$PVE_TOKEN" ]] && warn "$(t "Der Code enthält Zugangsdaten (Proxmox-Token) – nicht öffentlich teilen." "The code contains credentials (Proxmox token) – do not share it publicly.")"
  warn "$(t "Die Docker-API ist im ganzen Tailnet erreichbar. Teilen andere dein Tailnet: per ACL nur dem Hauptserver Zugriff auf ${TSIP}:2375 und ${PORTS} geben." "The Docker API is reachable from your whole tailnet. If others share it: allow only the main server to reach ${TSIP}:2375 and ${PORTS} via ACL.")"
fi
