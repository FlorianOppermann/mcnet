#!/usr/bin/env bash
# mcnet installer and updater.
#
#   curl -fsSL https://raw.githubusercontent.com/FlorianOppermann/mcnet/main/get.sh | sudo bash
#
# Run it again (or "mcnet update") to update: worlds, .env and your configuration stay.
#
# Options (after "bash -s --" when piping):
#   --role main|node    main server (proxy, lobby – players connect here) or an extra node
#                       for game servers; asked on the first install
#   --dir PATH          installation folder (default /opt/mcnet, nodes /opt/mcnet-node)
#   --version vX.Y.Z    a specific release instead of the latest
#   --zip FILE          install from a downloaded mcnet.zip instead of GitHub
#   --force             reinstall even if this version is already installed
#   --lang de|en        language (default: from the system locale)
#   everything else is passed to install.sh, e.g. --admin Name --port 25565 --yes
set -euo pipefail
# no interactive "restart services?" dialogs from apt/needrestart (Ubuntu)
export DEBIAN_FRONTEND=noninteractive NEEDRESTART_MODE=a

REPO="FlorianOppermann/mcnet"
DIR=""
ROLE=""
WANT="latest"
ZIP=""
FORCE=0
L=""
PASS=()
while [[ $# -gt 0 ]]; do
  case "$1" in
    --dir) DIR="${2:?}"; shift 2 ;;
    --role) ROLE="${2:?}"; shift 2 ;;
    --version) WANT="${2:?}"; shift 2 ;;
    --zip) ZIP="${2:?}"; shift 2 ;;
    --force) FORCE=1; shift ;;
    --lang) L="${2:?}"; shift 2 ;;
    -h|--help) sed -n '2,18p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) PASS+=("$1"); shift ;;
  esac
done
if [[ -z "$L" ]]; then
  case "${LC_ALL:-${LC_MESSAGES:-${LANG:-}}}" in de*|*_DE*|*_AT*|*_CH*) L=de ;; *) L=en ;; esac
fi
t() { if [[ "$L" == de ]]; then printf '%s' "$1"; else printf '%s' "$2"; fi; }
info() { printf '\033[1;36m==>\033[0m %s\n' "$*"; }
warn() { printf '\033[1;33m!!\033[0m  %s\n' "$*"; }
die()  { printf '\033[1;31m%s\033[0m %s\n' "$(t FEHLER: ERROR:)" "$*" >&2; exit 1; }

# --- Role: main server or node ------------------------------------------------------
if [[ -z "$ROLE" && -f /etc/mcnet.conf ]]; then
  ROLE="$(sed -n 's/^MCNET_ROLE=//p' /etc/mcnet.conf | tail -1)"
  [[ -z "$DIR" ]] && DIR="$(sed -n 's/^MCNET_DIR=//p' /etc/mcnet.conf | tail -1)"
  ROLE="${ROLE:-main}"
fi
if [[ -z "$ROLE" ]]; then
  if [[ -f "${DIR:-/opt/mcnet}/.env" ]]; then ROLE=main
  elif [[ -f "${DIR:-/opt/mcnet-node}/docker-compose.yml" ]] && grep -q 'mcnet-node' "${DIR:-/opt/mcnet-node}/docker-compose.yml"; then ROLE=node
  elif { true </dev/tty; } 2>/dev/null && [[ " ${PASS[*]:-} " != *" --yes "* ]]; then
    {
      echo
      echo "$(t "Was soll dieser Rechner werden?" "What should this machine become?")"
      echo "  1) $(t "Hauptserver – Proxy und Lobby, hier verbinden sich die Spieler" "Main server – proxy and lobby, players connect here")"
      echo "  2) $(t "Knoten – zusätzlicher Rechner für Spiel-Server eines bestehenden Hauptservers" "Node – extra machine for the game servers of an existing main server")"
      printf '\033[1;35m?\033[0m  %s [1] ' "$(t "Auswahl" "Choice")"
    } >/dev/tty
    IFS= read -r choice </dev/tty || true
    case "${choice:-1}" in 2|k|K|n|N|node|knoten|Knoten) ROLE=node ;; *) ROLE=main ;; esac
  else
    ROLE=main
  fi
fi
[[ "$ROLE" == main || "$ROLE" == node ]] || die "--role main|node"
if [[ -z "$DIR" ]]; then
  if [[ "$ROLE" == node ]]; then DIR=/opt/mcnet-node; else DIR=/opt/mcnet; fi
fi

[[ $EUID -eq 0 ]] || die "$(t "Bitte als root ausführen: curl -fsSL … | sudo bash" "Please run as root: curl -fsSL … | sudo bash")"
[[ "$(uname -s)" == Linux ]] || die "$(t "mcnet läuft nur unter Linux." "mcnet runs on Linux only.")"

# --- Tools ----------------------------------------------------------------------------
missing=()
for c in curl unzip; do command -v "$c" >/dev/null 2>&1 || missing+=("$c"); done
if [[ ${#missing[@]} -gt 0 ]]; then
  if command -v apt-get >/dev/null 2>&1; then
    info "$(t "Installiere" "Installing") ${missing[*]} …"
    apt-get update -qq && DEBIAN_FRONTEND=noninteractive apt-get install -y -qq "${missing[@]}" ca-certificates >/dev/null
  else
    die "$(t "Bitte zuerst installieren:" "Please install first:") ${missing[*]}"
  fi
fi

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

# --- Release --------------------------------------------------------------------------
if [[ -n "$ZIP" ]]; then
  [[ -f "$ZIP" ]] || die "$ZIP $(t "nicht gefunden" "not found")"
  cp "$ZIP" "$TMP/mcnet.zip"
  TAG=""
else
  if [[ "$WANT" == latest ]]; then API="https://api.github.com/repos/${REPO}/releases/latest"
  else API="https://api.github.com/repos/${REPO}/releases/tags/${WANT}"; fi
  JSON="$(curl -fsSL "$API")" || die "$(t "Release nicht gefunden" "Release not found"): ${WANT}"
  TAG="$(printf '%s' "$JSON" | grep -o '"tag_name": *"[^"]*"' | head -1 | sed -E 's/.*"([^"]*)"$/\1/')"
  URL="$(printf '%s' "$JSON" | grep -o '"browser_download_url": *"[^"]*/mcnet\.zip"' | head -1 | sed -E 's/.*"([^"]*)"$/\1/')"
  [[ -n "$URL" ]] || die "$(t "Im Release ${TAG} fehlt mcnet.zip." "Release ${TAG} has no mcnet.zip.")"
  INSTALLED="$(cat "$DIR/VERSION" 2>/dev/null || true)"
  if [[ ( -f "$DIR/.env" || -f "$DIR/node.conf" ) && "v${INSTALLED}" == "$TAG" && $FORCE -eq 0 ]]; then
    info "$(t "mcnet ${INSTALLED} ist schon aktuell." "mcnet ${INSTALLED} is already up to date.") ($(t "Neu einspielen mit --force" "reinstall with --force"))"
    exit 0
  fi
  info "$(t "Lade mcnet ${TAG} …" "Downloading mcnet ${TAG} …")"
  curl -fsSL -o "$TMP/mcnet.zip" "$URL" || die "$(t "Download fehlgeschlagen." "Download failed.")"
fi
unzip -q "$TMP/mcnet.zip" -d "$TMP/x"
SRC="$TMP/x/mcnet"
[[ -f "$SRC/install.sh" && -f "$SRC/node-install.sh" && -f "$SRC/velocity/plugins/mcnet-velocity.jar" ]] || die "$(t "mcnet.zip ist unvollständig." "mcnet.zip is incomplete.")"

# --- Node: only the node script and the mcnet command ----------------------------------
if [[ "$ROLE" == node ]]; then
  UPDATE=0
  [[ -f "$DIR/node.conf" || -f "$DIR/docker-compose.yml" ]] && UPDATE=1
  info "$( [[ $UPDATE -eq 1 ]] && t "Aktualisiere Knoten in" "Updating node in" || t "Installiere Knoten nach" "Installing node to") ${DIR}"
  mkdir -p "$DIR"
  for f in node-install.sh mcnet VERSION README.md README.de.md LICENSE THIRD_PARTY_NOTICES.md; do
    [[ -f "$SRC/$f" ]] && cp "$SRC/$f" "$DIR/$f"
  done
  chmod +x "$DIR/node-install.sh" "$DIR/mcnet"
  ARGS=(--lang "$L")
  [[ $UPDATE -eq 1 ]] && ARGS+=(--update)
  exec bash "$DIR/node-install.sh" "${ARGS[@]}" "${PASS[@]}"
fi

# --- Main server: copy files (keeps .env, data/, velocity/server/, extra plugins) -----------
UPDATE=0
[[ -f "$DIR/.env" ]] && UPDATE=1
if [[ $UPDATE -eq 1 ]]; then
  info "$(t "Aktualisiere ${DIR} von" "Updating ${DIR} from") $(cat "$DIR/VERSION" 2>/dev/null || echo "?") → $(cat "$SRC/VERSION")"
else
  info "$(t "Installiere nach" "Installing to") ${DIR}"
fi
mkdir -p "$DIR/velocity/plugins" "$DIR/velocity/config" "$DIR/lobby"
for f in install.sh node-install.sh import-server.sh bedrock.sh mcnet VERSION README.md README.de.md LICENSE THIRD_PARTY_NOTICES.md; do
  [[ -f "$SRC/$f" ]] && cp "$SRC/$f" "$DIR/$f"
done
chmod +x "$DIR"/*.sh "$DIR/mcnet" 2>/dev/null || true
if [[ -f "$DIR/docker-compose.yml" ]] && ! cmp -s "$SRC/docker-compose.yml" "$DIR/docker-compose.yml"; then
  BAK="docker-compose.yml.bak-$(date +%Y%m%d-%H%M%S)"
  cp "$DIR/docker-compose.yml" "$DIR/$BAK"
  warn "$(t "docker-compose.yml ersetzt – deine alte Fassung liegt in ${BAK}. Eigene Werte gehören in .env." "docker-compose.yml replaced – your old version is in ${BAK}. Put own values into .env.")"
fi
cp "$SRC/docker-compose.yml" "$DIR/docker-compose.yml"
if [[ ! -f "$DIR/velocity/config/velocity.toml" ]]; then
  cp "$SRC/velocity/config/velocity.toml" "$DIR/velocity/config/velocity.toml"
elif ! cmp -s "$SRC/velocity/config/velocity.toml" "$DIR/velocity/config/velocity.toml"; then
  cp "$SRC/velocity/config/velocity.toml" "$DIR/velocity/config/velocity.toml.new"
  warn "$(t "velocity.toml bleibt wie sie ist – die neue Vorlage liegt als velocity.toml.new daneben." "velocity.toml kept as is – the new template is next to it as velocity.toml.new.")"
fi
cp "$SRC/velocity/plugins/mcnet-velocity.jar" "$DIR/velocity/plugins/mcnet-velocity.jar"
cp "$SRC/lobby/mcnet-lobby.jar" "$DIR/lobby/mcnet-lobby.jar"

# --- Set up / start ---------------------------------------------------------------------
ARGS=(--lang "$L")
[[ $UPDATE -eq 1 ]] && ARGS+=(--update)
exec bash "$DIR/install.sh" "${ARGS[@]}" "${PASS[@]}"
