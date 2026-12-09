#!/usr/bin/env bash
# Übernimmt einen bestehenden Minecraft-Server (z. B. Craftoria) nach mcnet.
# Kopiert den Ordner – das Original bleibt als Sicherung unverändert liegen.
#
# Aufruf (als root, im mcnet-Ordner):
#   ./import-server.sh <name> <quellordner> [systemd-dienst]
# Beispiel:
#   ./import-server.sh craftoria /opt/craftoria craftoria.service
set -euo pipefail
cd "$(dirname "$0")"

info() { printf '\033[1;36m==>\033[0m %s\n' "$*"; }
warn() { printf '\033[1;33m!!\033[0m  %s\n' "$*"; }
die()  { printf '\033[1;31mFEHLER:\033[0m %s\n' "$*" >&2; exit 1; }

[[ $EUID -eq 0 ]] || die "Bitte als root ausführen."
[[ $# -ge 2 ]] || die "Aufruf: $0 <name> <quellordner> [systemd-dienst]"
NAME="$1"
SRC="${2%/}"
SERVICE="${3:-}"
DEST="data/servers/$NAME"

[[ "$NAME" =~ ^[a-z0-9][a-z0-9-]{0,23}$ ]] || die "Name: nur a-z, 0-9 und -, max. 24 Zeichen."
[[ -d "$SRC" ]] || die "Ordner $SRC gibt es nicht."
[[ -f "$SRC/server.properties" ]] || die "In $SRC liegt keine server.properties – ist das ein Server-Ordner?"
[[ ! -e "$DEST" ]] || die "$DEST gibt es schon. Anderen Namen wählen oder den Ordner erst entfernen."
docker ps -a --format '{{.Names}}' 2>/dev/null | grep -qx "mcnet-$NAME" \
  && die "Ein mcnet-Server '$NAME' existiert schon."

# --- laufenden Dienst stoppen ---------------------------------------------------
if [[ -n "$SERVICE" ]] && systemctl is-active --quiet "$SERVICE"; then
  warn "$SERVICE läuft noch. Die Welt muss beim Kopieren gespeichert und geschlossen sein."
  read -rp "Jetzt stoppen? Spieler werden getrennt. [j/N] " ok
  [[ "$ok" =~ ^[jJyY]$ ]] || die "Abgebrochen."
  systemctl stop "$SERVICE"
  info "$SERVICE gestoppt."
fi
if [[ -n "$SERVICE" ]]; then
  read -rp "$SERVICE beim Booten nicht mehr automatisch starten (disable)? [J/n] " ok
  if [[ ! "$ok" =~ ^[nN]$ ]]; then
    systemctl disable "$SERVICE" >/dev/null 2>&1 || true
    info "$SERVICE startet nicht mehr automatisch (wieder einschalten: systemctl enable $SERVICE)."
  fi
fi
SRC_REAL="$(readlink -f "$SRC")"
still_running=""
for pid in $(pgrep java 2>/dev/null || true); do
  [[ "$(readlink -f "/proc/$pid/cwd" 2>/dev/null)" == "$SRC_REAL" ]] && still_running="$pid"
done
if [[ -n "$still_running" ]]; then
  warn "Es läuft noch ein Prozess aus $SRC – bitte erst den Server stoppen."
  read -rp "Trotzdem fortfahren? [j/N] " ok
  [[ "$ok" =~ ^[jJyY]$ ]] || exit 1
fi

# --- Platz prüfen -----------------------------------------------------------------
need=$(du -sb --exclude=logs --exclude=crash-reports "$SRC" | cut -f1)
free=$(df -B1 --output=avail data/servers | tail -1 | tr -d ' ')
info "Größe: $((need / 1024 / 1024)) MB, frei: $((free / 1024 / 1024)) MB"
(( free > need + 1024*1024*1024 )) || die "Zu wenig Speicherplatz (mind. 1 GB Puffer nötig)."

# --- kopieren -------------------------------------------------------------------
info "Kopiere $SRC → $DEST …"
mkdir -p "$DEST"
if command -v rsync >/dev/null 2>&1; then
  rsync -a --info=progress2 --exclude=logs/ --exclude=crash-reports/ "$SRC/" "$DEST/"
else
  cp -a "$SRC/." "$DEST/"
  rm -rf "$DEST/logs" "$DEST/crash-reports"
fi
find "$DEST" -maxdepth 3 -name session.lock -delete 2>/dev/null || true
chown -R 1000:1000 "$DEST"

# --- Loader und Version erkennen -------------------------------------------------
TYPE="" MC="" LV=""
nf=$(ls -1 "$DEST/libraries/net/neoforged/neoforge" 2>/dev/null | sort -V | tail -1 || true)
fg=$(ls -1 "$DEST/libraries/net/minecraftforge/forge" 2>/dev/null | sort -V | tail -1 || true)
if [[ -n "$nf" ]]; then
  TYPE=neoforge
  LV="$nf"
  IFS=. read -r a b _ <<<"$nf"
  if (( a >= 26 )); then MC="$a.$b"; elif [[ "$b" == "0" ]]; then MC="1.$a"; else MC="1.$a.$b"; fi
elif [[ -n "$fg" ]]; then
  TYPE=forge
  MC="${fg%%-*}"
  LV="${fg#*-}"
elif ls "$DEST"/fabric-server-launch*.jar "$DEST"/.fabric >/dev/null 2>&1; then
  TYPE=fabric
fi

RAM=""
if [[ -f "$DEST/user_jvm_args.txt" ]]; then
  RAM=$(grep -oE -- '-Xmx[0-9]+[GgMm]' "$DEST/user_jvm_args.txt" | head -1 | sed 's/-Xmx//' || true)
fi
RAM="${RAM:-6G}"
RAM="${RAM^^}"

echo
info "Fertig kopiert. Das Original in $SRC bleibt unverändert."
if [[ -n "$TYPE" && -n "$MC" ]]; then
  echo "    Erkannt: $TYPE $MC${LV:+ (Loader $LV)}, bisher -Xmx$RAM"
  echo
  echo "    Jetzt im Spiel (als Admin) eingeben:"
  echo
  printf '      /mc create %s %s %s%s ram=%s\n' "$NAME" "$TYPE" "$MC" "${LV:+ loaderversion=$LV}" "$RAM"
else
  warn "Loader/Version nicht erkannt. Befehl selbst zusammenstellen, z. B.:"
  echo "      /mc create $NAME neoforge 1.21.1 loaderversion=21.1.249 ram=$RAM"
fi
echo
echo "    mcnet erkennt den vorhandenen Ordner, behält Welt, Mods und Configs und ergänzt nur"
echo "    die Proxy-Mod. Verbinden danach direkt mit: $NAME.<deine-adresse>"
warn "Tipp RAM: Velocity und Lobby brauchen zusammen ~2 GB. Passt es nicht, meldet mcnet beim Start,"
warn "wie viel frei ist – dann ram= kleiner wählen (z. B. 4G)."
