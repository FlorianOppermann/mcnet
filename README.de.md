# mcnet – Minecraft-Server on the go

*English overview: [README.md](README.md)*

Ein Minecraft-Netzwerk: Du joinst, landest in der Lobby und kannst per Befehl
jederzeit einen neuen Server in beliebiger Version erstellen. Das Netzwerk lädt die
passende Server-Software selbst herunter, startet den Server und verbindet dich.

```
Spieler ──► Velocity (Port 25565) ──► Lobby (Paper)
                │  + mcnet-Plugin
                │  + ViaVersion/ViaBackwards
                ▼
          docker-socket-proxy ──► Docker ──► mcnet-<name>   (itzg/minecraft-server)
```

- **Velocity** ist der einzige öffentliche Eingang. Die Spieler-Server haben keine
  offenen Ports.
- Das **mcnet-Plugin** legt jeden Server als eigenen Docker-Container an. Die
  Konfiguration steckt in Docker-Labels, eine Datenbank gibt es nicht.
- **itzg/minecraft-server** lädt Paper, Purpur oder Fabric in der gewünschten
  Version und wählt automatisch das passende Java.
- **ViaVersion/ViaBackwards** auf dem Proxy übersetzen zwischen Client- und
  Server-Version. Mit einem aktuellen Client kommst du also auch auf einen
  1.16-Server.
- **Schlafmodus:** Ein leerer Server stoppt nach 10 Minuten. Beim nächsten Join
  (`/mc join`, `/server`, Klick in `/mc list`) startet er automatisch wieder. Die
  Welt bleibt dabei erhalten.

## Installation (Debian/Ubuntu, ARM oder x86)

Auf dem Server als root:

```bash
curl -fsSL https://raw.githubusercontent.com/FlorianOppermann/mcnet/main/get.sh | sudo bash
```

Der Installer fragt zuerst, ob der Rechner **Hauptserver** (Proxy und Lobby, hier verbinden sich
die Spieler) oder **Knoten** (zusätzlicher Rechner für Spiel-Server, siehe
[Homelab-Knoten](#homelab-knoten)) werden soll. Als Hauptserver lädt er das neueste Release nach
`/opt/mcnet`, installiert bei Bedarf Docker und fragt kurz nach: Minecraft-Name (Admin), Port, RAM pro Server, wie viele Server
gleichzeitig laufen dürfen, und Zeitzone. Die Vorschläge in `[Klammern]` berechnet er aus dem
RAM des Servers – Enter übernimmt sie. Auf Wunsch öffnet er die Ports in `ufw` und richtet
Tailscale samt Web-Dashboard ein. In der **Cloud-Firewall** (z. B. Hetzner) musst du TCP 25565
und TCP 8100 (Live-Karte) selbst freigeben.

Ohne Fragen, z. B. für Skripte:

```bash
curl -fsSL https://raw.githubusercontent.com/FlorianOppermann/mcnet/main/get.sh \
  | sudo bash -s -- --admin DeinName --port 25565 --max-ram 4G --yes
```

Weitere Optionen: `--role main|node`, `--dir`, `--version v0.15.1`, `--zip mcnet.zip` (offline), `--tailscale no`,
`--ufw no`, `--lang de|en`. Ein Zip-Release lässt sich auch von Hand entpacken und mit
`./install.sh` einrichten.

### Der Befehl `mcnet`

| Befehl | |
|---|---|
| `mcnet status` | Zustand von Proxy, Lobby und Spiel-Servern, Port, Dashboard-Adresse |
| `sudo mcnet update` | neueste Version einspielen – Welten, `.env` und Einstellungen bleiben |
| `mcnet logs [velocity\|lobby\|<server>]` | Log live verfolgen |
| `sudo mcnet restart [velocity\|lobby\|all]` | neu starten |
| `sudo mcnet start` / `stop` | ganzes Netzwerk starten/stoppen |
| `mcnet console` | Velocity-Konsole (verlassen mit Strg+P, Strg+Q) |
| `sudo mcnet dashboard` | Tailscale + Web-Dashboard einrichten |
| `sudo mcnet bedrock` | Bedrock-Crossplay einrichten/aktualisieren |
| `sudo mcnet config` | `.env` bearbeiten und übernehmen |
| `/mc backup <server>` · `/mc backups` | Backups (im Spiel/Dashboard, siehe unten) |
| `sudo mcnet zram [on\|off]` | komprimierten Swap im RAM einrichten (ohne zram im Kernel: 2-GB-Swap-Datei) |
| `sudo mcnet velocity [stable\|experimental]` | Velocity-Version wählen – `experimental` für ganz neue Minecraft-Versionen |
| `sudo mcnet node add <code>` · `mcnet node list` · `sudo mcnet node remove <name>` | Knoten verwalten |
| `sudo mcnet uninstall` | mcnet entfernen (siehe unten) |

Beim Update werden nur die mcnet-Dateien ersetzt. Eine selbst geänderte `docker-compose.yml`
wird vorher gesichert (`docker-compose.yml.bak-…`), eine geänderte `velocity.toml` bleibt
unangetastet. ViaVersion/ViaBackwards werden bei jedem Update neu geladen, damit neue
Minecraft-Versionen sofort gehen.

### Einrichtungs-Assistent

Nach der Installation führt ein Assistent in vier Schritten zum fertigen Netzwerk:
**ersten Server anlegen**, **Regeln & Grenzen** (Whitelist, Admins, wer eigene Server anlegen darf,
RAM, Schlafmodus), **Lobby gestalten** (Spawn, NPCs/Portale zu den Servern, MOTD) und **Extras**
(Dashboard, Discord, Bedrock, Live-Karte). Er erscheint, wenn du als Admin die Lobby betrittst, und
ist jederzeit mit `/mc setup` oder im Admin-Menü unter *Einrichtung* erreichbar. Im Dashboard steht
derselbe Stand unter *Einrichtung* – du kannst also im Spiel anfangen und im Browser weitermachen.
`/mc setup hide` blendet ihn aus, `/mc setup show` holt ihn zurück, `/mc setup reset` fängt von vorn an.

### Deinstallieren

```bash
sudo mcnet uninstall
```

Fragt zur Sicherheit nach (Wort eintippen) und bietet an, Welten und Einstellungen vorher als Archiv
in `/root/mcnet-backup-….tar.gz` zu sichern. Dann entfernt er alle mcnet-Container, auf Wunsch die
Docker-Images, die Dashboard-Freigabe in Tailscale, die ufw-Regeln, den Ordner und den
`mcnet`-Befehl. Docker und Tailscale selbst bleiben, wenn du nichts anderes sagst – andere Dienste
könnten sie nutzen. Auf einem Knoten entfernt `sudo mcnet uninstall` den Knoten samt seiner Server;
auf dem Hauptserver danach `sudo mcnet node remove <name>`.

> **Läuft auf dem Server schon ein anderer Minecraft-Server auf 25565** (z. B.
> Craftoria per systemd)? Dann setzt du in `.env` `MC_PORT=25566` und rufst
> `docker compose up -d` auf. Den RAM musst du dir dann teilen. `MCNET_MAX_RUNNING`
> und `MCNET_MAX_RAM` stellst du entsprechend niedrig ein.

## Lobby

Das Plugin **mcnet-lobby** (liegt in `data/lobby/plugins/`) macht die Lobby bedienbar:

- **Kompass** (Slot 5): Serverauswahl mit Status. Ein Klick tritt bei und weckt schlafende Server.
- **Netherstern** (nur Admins, Slot 9): Admin-Menü
  - *Server verwalten:* starten, stoppen, Logs, OP, löschen (mit Bestätigung), neuer Server
  - *Netzwerk-Limits:* max. Server, Standard-/Max-RAM, Idle-Zeit, MOTD – live, ohne Neustart
  - *Spieler & Rechte:* Whitelist an/aus, Spieler hinzufügen/entfernen, Admins, OP vergeben
  - *Lobby:* Spawn setzen, Zeit und Wetter festsetzen, Baumodus
- **Neuer Server:** Dialog-Fenster mit Name, Typ, Version, RAM, Modus, Schwierigkeit, Welt und
  Seed. Clients unter 1.21.6 bekommen stattdessen den klickbaren Chat-Assistenten (`/mc wizard`).
- **Server-Untermenü** (Admin-Menü → Server verwalten → Server): Start/Stop, Logs, OP, Löschen,
  dazu *Immer an*, *Neu starten*, *Plugins / Mods*, *Klonen*, *Als Vorlage speichern*,
  *Welt zurücksetzen* und *Neue Map*.
- **Anzeige:** Seitenleiste mit Spielerzahl, laufenden Servern und freiem RAM, Tablist mit Netzwerk-Status.
- **Schutz:** Spawn beim Join, kein Schaden, kein Hunger, Void → Spawn, Blöcke und Items geschützt.
  Doppelsprung mit der Leertaste.
- **Portale, NPCs & Orte** (Admin-Menü, Endportalrahmen oben): NPCs mit beliebigem Spieler-Skin, die
  Spieler anschauen; Portale als markierter Bereich; gespeicherte Orte (`/warp <name>`). Ziele sind
  `server:<name>` oder `warp:<name>`. Über NPCs und Portalen zeigt ein Hologramm Status, Spielerzahl
  und Typ/Version live an. Gespeichert in `data/lobby/plugins/mcnet-lobby/objects.json`.
- **Parkour** (Admin-Menü → *Parkour*): Strecken mit Start, Checkpoints und Ziel, Zeitmessung und
  Bestenliste – siehe [Parkour](#parkour).
- **Moderation** (Admin-Menü → *Moderation*; Moderatoren bekommen dafür einen eigenen Netherstern):
  Online-Spieler, Reports und aktive Strafen per Klick – siehe [Moderation](#moderation).
- Befehle in der Lobby: `/menu`, `/adminmenu`, `/build` (Baumodus), `/lobbyop <spieler>`, `/warp`,
  `/npc create|remove|skin|target`, `/portal pos1|pos2|create|remove`, `/parkour [leave]`

Whitelist, Admins, Limits und MOTD speichert Velocity in `velocity/server/plugins/mcnet/state.json`.
Die Lobby-Einstellungen liegen in `data/lobby/plugins/mcnet-lobby/lobby.properties`.

## Befehle

| Befehl | Wer | |
|---|---|---|
| `/mc list` | alle | Server mit Status, Klick auf **[Beitreten]** |
| `/mc join <name>` | alle | beitreten, startet den Server bei Bedarf |
| `/mc info <name>` | alle | Details |
| `/lobby` oder `/hub` | alle | zurück in die Lobby |
| `/mc create <name> <typ> [version] [optionen]` | Admins | neuen Server erstellen |
| `/mc types` | alle | Typen und Optionen |
| `/mc start` / `/mc stop <name>` | Admins | manuell starten oder schlafen legen |
| `/mc logs <name> [zeilen]` | Admins | letzte Logzeilen, z. B. bei Absturz |
| `/mc delete <name> confirm` | Admins | Server samt Welt löschen |
| `/mc wizard` | Admins | Server per Klick im Chat zusammenstellen |
| `/mc whitelist [on\|off\|add\|remove\|list]` | Admins | Whitelist fürs ganze Netzwerk (Admins kommen immer rein) |
| `/mc admins [add\|remove\|list]` | Admins | zusätzliche Admins (die aus `.env` bleiben fest) |
| `/mc settings` / `/mc set <key> <wert>` | Admins | Limits live ändern: `maxrunning`, `defaultram`, `maxram`, `idle` |
| `/mc motd <text\|reset>` | Admins | Text in der Serverliste (MiniMessage) |
| `/mc op <server> <spieler>` | Admins | OP auf einem laufenden Server |
| `/mc template list\|save\|create\|delete …` | Admins | Vorlagen verwalten (siehe unten) |
| `/mc clone <quelle> <neu>` | Admins | Server samt Welt kopieren (Quelle gestoppt) |
| `/mc reset <name> confirm` | Admins | Welt zurücksetzen (Map bzw. Vorlagenwelt wird neu eingesetzt) |
| `/mc map <name> <https-link.zip>` | Admins | neue Map in einen gestoppten Server einsetzen |
| `/mc plugins <name> [list\|search <text>\|add <slug>\|remove <datei>]` | Admins | Plugins/Mods von Modrinth |
| `/mc restart <name> [sekunden]` | Admins | Neustart mit Countdown im Chat |
| `/mc always <name> on\|off` | Admins | „Immer an“: nie schlafen, startet automatisch |
| `/mc set restart <HH:mm\|off>` | Admins | täglicher Neustart aller laufenden Server (5 min Countdown) |
| `/mc link` | alle | Code für die Verknüpfung mit Discord |
| `/mc web [list\|remove <name>]` | Admins | Code fürs Web-Dashboard / Konten verwalten |
| `/mc nodes [reload\|wake <knoten>]` | Admins | Knoten (Hetzner, Homelab) mit Status |
| `/mc move <server> <knoten>` | Admins | Server samt Welt auf einen anderen Knoten umziehen |
| `/mc update [server]` | Admins | Updates prüfen bzw. einspielen |
| `/mc creators [add\|remove <spieler>\|limit <anzahl> <ram>]` | Admins | wer eigene Server erstellen darf |
| `/mc access <server> [open\|private\|add\|remove]` | Besitzer/Admins | Zugang zu Spieler-Servern |
| `/stats [spieler]` | alle | Spielzeit, Kills, Tode, Blöcke, Strecken, Fortschritte (auch `/mc stats`) |
| `/stats top <wert> [server] [woche]` | alle | Rangliste, z. B. `/stats top kills woche`, `/stats top erze survival` |
| `/mc stats public on\|off` | Admin | öffentliche Statistik-Seite an/aus |
| `/party invite\|accept\|leave\|kick\|list` · `/pc <text>` | alle | Party, die dem Leiter folgt |
| `/invite <spieler>` | alle | auf den eigenen aktuellen Server einladen |
| `/report <spieler> <grund>` | alle | jemanden beim Team melden |
| `/ban <spieler> [dauer] [grund]` · `/unban` | Team | netzwerkweit bannen, Dauer z. B. `30m`, `2h`, `3d`, `dauerhaft` |
| `/mute <spieler> [dauer] [grund]` · `/unmute` | Team | stummschalten |
| `/kick <spieler> [grund]` · `/warn <spieler> <grund>` | Team | rauswerfen bzw. verwarnen |
| `/history <spieler>` · `/reports [all\|close <nr>\|tp <nr>]` | Team | Verlauf, Reports bearbeiten |
| `/mc team [add\|remove] <spieler>` | Admins | Moderatoren ernennen |
| `/mc maintenance [server] on\|off [18:00\|2h] [grund]` | Admins | Wartungsmodus fürs Netzwerk oder einen Server |
| `/mc log [suche]` | Admins | Protokoll: wer hat was gemacht |
| `/parkour [leave]` | alle | Parkour-Strecken der Lobby |
| `/map [hide\|show]` | alle | Link zur Live-Karte, sich darauf verstecken |
| `/mc livemap [<server> on\|off\|render\|info]` | Admins | Live-Karte pro Server (`info` = Fehlersuche) |

Admins legst du in `.env` unter `MCNET_ADMINS=Name1,Name2` fest. Mit `*` darf jeder
Server erstellen. Mit LuckPerms auf Velocity geht alternativ die Permission
`mcnet.admin`. Alle Befehle funktionieren auch in der Velocity-Konsole
(`docker attach mcnet-velocity`, verlassen mit Strg+P, Strg+Q).

### Beispiele

```
/mc create test paper
/mc create skyblock paper 1.21.4 ram=3G
/mc create retro paper 1.16.5 seed=-4172144997902289642
/mc create bau fabric 1.21.1 mode=creative level=flat modrinth=lithium,worldedit
/mc create neu purpur 26.1 difficulty=hard hardcore=true
```

**Typen:** `paper` (ab 1.13), `purpur` (ab 1.14), `fabric` (ab 1.16). `vanilla` wird
zu Fabric ohne Gameplay-Mods, weil echtes Vanilla hinter einem Proxy nicht sicher
funktioniert.

**Optionen:** `ram=`, `seed=`, `mode=`, `difficulty=`, `level=` (normal, flat,
amplified, large_biomes), `hardcore=`, `pvp=`, `view=`, `maxplayers=`,
`modrinth=slug1,slug2` (Plugins oder Mods von Modrinth), `java=17` (Java-Version
erzwingen), `map=https://….zip` (fertige Map), `template=<vorlage>`, `node=homelab` (auf dem Homelab-Knoten).

### Modpacks

```
/mc create craftoria2 modpack 1.21.1 pack=curseforge:craftoria loader=neoforge ram=6G
/mc create cobble modpack 1.21.1 pack=modrinth:cobblemon-fabric loader=fabric
/mc create atm modpack 1.21.1 pack=https://www.curseforge.com/minecraft/modpacks/all-the-mods-10 loader=neoforge
```

- `pack=` ist `curseforge:<slug>`, `modrinth:<slug>` oder der Link zur Modpack-Seite (auch zu einer bestimmten Version).
- Minecraft-Version und `loader=` (neoforge, forge, fabric) stehen auf der Modpack-Seite.
- mcnet lädt automatisch die Proxy-Mod (Proxy-Compatible-Forge bzw. FabricProxy-Lite) und trägt das Secret ein.
- Spieler brauchen das gleiche Pack im Launcher und wechseln aus der Lobby wie gewohnt. Forge-Packs bis 1.20.1
  brauchen dafür zusätzlich das Velocity-Plugin *Ambassador*.
- Der erste Start dauert lange (alle Mods werden geladen), Standard-RAM für Modpacks ist 6G (höchstens `maxram`).

### Bestehenden Server übernehmen (z. B. Craftoria)

```bash
cd /opt/mcnet
./import-server.sh craftoria /opt/craftoria craftoria.service
```

Das Skript stoppt (und deaktiviert auf Wunsch) den alten Dienst, kopiert den Ordner nach
`data/servers/craftoria` (Original bleibt liegen), erkennt Loader und Version und zeigt den passenden
Befehl, z. B. `/mc create craftoria neoforge 1.21.1 loaderversion=21.1.249 ram=4G`. Welt, Mods und
Configs bleiben erhalten; mcnet ergänzt nur die Proxy-Mod. Typen dafür: `neoforge`, `forge` (mit
`loaderversion=`), `fabric`.

### Modpack-Ersteller (Dashboard)

Für Fabric-, NeoForge- und Forge-Server gibt es beim Server den Reiter „Modpack“: Mods, Resource- und
Shaderpacks auf Modrinth suchen und hinzufügen (passend zu Loader und Minecraft-Version, Pflicht-
Abhängigkeiten kommen automatisch mit), eigene Config-Dateien hochladen. mcnet erkennt aus Modrinth, ob
eine Mod auf den Server, den Client oder beide gehört (änderbar). „Übernehmen“ legt Server-Mods und
Configs auf den Server und veröffentlicht eine neue Pack-Version; die Spieler laden das Client-Pack als
`.mrpack` über einen unerratbaren Link (auf dem Karten-Port, `/mc modpack <server>` im Spiel, Meldung in
Discord) und importieren es in Prism Launcher oder der Modrinth App. „Neuer Link“ macht den alten
ungültig.

### Plugin-/Mod-Pakete

Bündel, die man je Server mit einem Schalter an- und ausmacht – im Dashboard beim Server
(Reiter „Plugins/Mods“), beim Erstellen (`packs=komfort,bauen`) oder mit `/mc packs <server> on|off <paket>`.

| Paket | Paper/Purpur | Fabric | NeoForge / Forge |
|---|---|---|---|
| `performance` | – (spark & Optimierungen sind eingebaut) | spark, Lithium, FerriteCore, ModernFix, Krypton | spark, (Lithium), FerriteCore, ModernFix |
| `komfort` | EssentialsX, LuckPerms, TAB | Essential Commands, LuckPerms, TAB | LuckPerms, TAB |
| `bauen` | WorldEdit, CoreProtect, GriefPrevention | WorldEdit, Ledger, Flan | WorldEdit, Flan |
| `admin` | mcnet-admin (mitgeliefert, siehe unten) | – | – |
| `economy` | mcnet-economy + VaultUnlocked (mitgeliefert) | – | – |

Eigene Pakete legt man im Dashboard unter „Pakete“ an (Modrinth-Namen oder -Links) oder mit
`/mc packs create <name> <projekt,projekt>`. Bei jedem Start holt mcnet die neueste Version, die zur
Plattform und Minecraft-Version passt – samt Pflicht-Abhängigkeiten – aus einem gemeinsamen
Zwischenspeicher (`data/…/plugin-cache`) bzw. von Modrinth. Ausschalten entfernt nur Dateien, die mcnet
selbst hingelegt hat; was schon liegt (Modpack, von Hand), wird nicht doppelt installiert. Ist
Modrinth nicht erreichbar, bleibt alles, wie es ist.

### Mitgelieferte Plugins: Admin-Menü und Geld

Zwei Plugins bringt mcnet selbst mit (im Velocity-Jar, kein Download nötig). Sie laufen auf
Paper/Purpur ab 1.21 und werden wie die anderen Pakete pro Server eingeschaltet (`admin`, `economy`).

**Admin-Menü (`/admin`, für OPs):**
- Spielregeln, Schwierigkeit, Zeit und Wetter (siehe auch [Spielregeln](#spielregeln) – das geht ohne Plugin auf jedem Server)
- Spieler: Inventar und Endertruhe live ansehen und ändern, heilen & sättigen, Spielmodus, hin- und herteleportieren
- Köpfe: von jedem Spielernamen oder aus einer Textur (Wert von minecraft-heads.com, Textur-Link oder Hash)
- Verzaubern: das Item in der Hand mit jeder Verzauberung, auch über dem Maximum (bis 255) und auf Items,
  die sie normalerweise nicht bekommen; Shift-Klick entfernt
- Kurzbefehle: `/admin invsee|endersee|heal <spieler>`, `/admin head <name|textur>`, `/admin enchant <verzauberung> <stufe>`
- Eigene Verzauberungen mit neuer Wirkung sind vorbereitet (`admin/…/enchant/CustomEnchant`), eingebaut ist noch keine.

**Geld (`economy`)** – Nachfolger von SimpleEconomy: `/money [spieler]`, `/pay <spieler> <betrag>`,
`/baltop`, für OPs `/eco give|take|set|reset`. Kontostände gelten je Server (`plugins/mcnet-economy/balances.json`),
Währung und Startguthaben in `config.json` daneben. Über [VaultUnlocked](https://modrinth.com/plugin/vaultunlocked)
(kommt mit dem Paket) nutzen Shops, Jobs- und Grundstücks-Plugins dasselbe Geld.

### Spielregeln

Für jeden laufenden Server – Paper, Fabric/Vanilla, Modpacks – über RCON: im Dashboard beim Server der
Reiter **Spielregeln**, in der Lobby im Server-Menü (auch Besitzer von Spieler-Servern) oder mit

```
/mc rules <server>                       Liste mit Schaltern zum Anklicken
/mc rules <server> players_sleeping_percentage 50
/mc rules <server> random_tick_speed 10
/mc rules <server> difficulty hard       (auch time day|night, weather clear|rain)
```

Dabei sind u. a. Schlafen (Prozent der Spieler), Zufallsticks, Tag-Nacht-Zyklus, Wetter, Inventar behalten,
Mob-Griefing, PvP, Phantome, Feuer und Fallschaden. Seit Minecraft 1.21.11 heißen die Spielregeln anders
(`keep_inventory` statt `keepInventory`); mcnet erkennt das selbst und nimmt für jeden Server die richtigen Namen.

### Backups

```
/mc backup survival                 # jetzt sichern (läuft der Server, im Betrieb)
/mc backup survival list            # Backups anzeigen
/mc backup survival restore 2 confirm
/mc backups schedule 04:30          # täglich; oder 6h, oder off (Standard)
/mc backups node homelab            # alle Backups auf einem Backup-Knoten sammeln (default = beim Server)
```

Gesichert wird der ganze Server-Ordner (ohne Logs und `world.old-*`) als `.tar.gz` unter
`<Server-Ordner>/.backups/<server>/` – standardmäßig auf dem Knoten, auf dem der Server liegt. Laufende
Server sichert mcnet im Betrieb (`save-off`, `save-all flush`, danach `save-on`). Je Server bleiben die
letzten 3 Backups; vor dem Einspielen wird der aktuelle Stand zusätzlich gesichert. Der Zeitplan
sichert nur Server, die seit ihrem letzten Backup liefen, und meldet das Ergebnis in Discord.
Einzelne Server nimmt `/mc backup <server> auto off` aus. Im Dashboard: Seite „Backups“ (Zeitplan,
Ort) und beim Server der Reiter „Backups“ (sichern, einspielen).

### Welt vorgenerieren

```
/mc create survival paper 1.21.4 pregen=3000 border=true
```

`pregen=` ist der Radius in Blöcken um 0/0 (100–30000). mcnet installiert
[Chunky](https://modrinth.com/plugin/chunky) und startet es nach dem ersten Start. Gibt es das
Plugin für eine ganz neue Version (z. B. Paper-Experimental) noch nicht, nimmt mcnet die neueste
Plugin-Version; bei Mod-Servern ohne passendes Chunky wird der Server ohne Vorgenerierung erstellt. Bis alles generiert ist, ist der Server **gesperrt**: wer beitreten will, wartet in der
Lobby und wird danach automatisch verbunden. In der Zeit schläft der Server nicht ein; nach einem
Neustart geht es weiter. `border=true` setzt zusätzlich die Weltgrenze auf den Radius
(Durchmesser 2 × Radius). Stand: `/mc pregen <name>`, Dashboard und Kompass; abbrechen mit
`/mc pregen <name> stop`. Faustregel: Radius 2000 ≈ 62 500 Chunks, auf dem ARM-Server je nach
Welt grob 10–30 Minuten. Nur für Admins; bei Direktverbindung (Vanilla) nicht möglich.

### Eigene Server-Jars & Paper-Experimental

Neue Minecraft-Version, bevor Paper sie als stabil freigibt? Paper mit Experimental-Builds:

```
/mc create neu paper 26.4 channel=experimental
```

Im Dashboard ist das der Haken „Experimental-Builds“ beim Typ Paper.

Velocity muss die neue Version auch kennen – sonst meldet es „Incompatible client! Please use
1.7.2-26.3“. Unterstützt die stabile Velocity-Version sie noch nicht:

```
sudo mcnet velocity experimental   # neuester Velocity-Build, auch vor der stabilen Freigabe
sudo mcnet velocity stable         # später zurück zur stabilen Version
```

Solange die Lobby (und ViaVersion) die neue Version noch nicht kann, schickt mcnet solche Clients
automatisch direkt auf einen Server mit genau ihrer Version (läuft er nicht, wird er gestartet und
man verbindet sich eine Minute später erneut). Gezielt geht es auch über `<server>.<adresse>`.

Jede andere Server-Jar geht mit dem Typ `custom` – im Dashboard unter *Neuer Server → Eigene
Server-Jar* hochladen (bis 512 MB) oder per Link:

```
/mc create test custom jar=https://example.com/server.jar
/mc create test custom 26.4 jar=https://… jarkind=paper   # Erkennung überschreiben
```

mcnet schaut in die Jar und entscheidet, wie sie eingebunden wird:

| Jar | Erkannt an | Verbindung |
|---|---|---|
| Paper, Purpur, Folia (Paperclip) | `io/papermc/paperclip` | ganz normal über Lobby und `/mc join` |
| Fabric-Server-Launcher | `net/fabricmc`, `install.properties` | über das Netzwerk, `fabric-api` + FabricProxy-Lite werden ergänzt |
| Vanilla, Spigot, Forge, Unbekanntes | alles andere | **Direktverbindung**: eigener Port (25600–25619), Online-Modus an |

Die Minecraft-Version wird aus der Jar gelesen (sonst die eingegebene). Server mit Direktverbindung
können nicht hinter dem Proxy laufen: Spieler fügen `<server-ip>:<port>` im Mehrspieler-Menü hinzu
(steht in `/mc info`, im Dashboard und im Kompass; `/mc join` zeigt die Adresse an). Dafür den Port
in der **Hetzner-Firewall** freigeben – Docker-Ports umgehen `ufw`. Direkt-Server laufen nur auf dem
Hauptserver und schlafen wie alle anderen ein, wenn (per RCON gezählt) niemand online ist. Ist die
Netzwerk-Whitelist an, wird sie beim Start samt Admins übernommen; Netzwerk-Chat, Bans und
Wartungsmodus greifen dort nicht. Eigene Jars dürfen nur Admins verwenden. Port-Bereich:
`MCNET_DIRECT_PORTS` in der `.env`.

### Maps per Link

```
/mc create parkour paper 1.21.4 map=https://example.com/parkour.zip
/mc map parkour https://www.dropbox.com/s/…/neu.zip?dl=0
```

Die Zip wird geladen (höchstens 4 GB), der Ordner mit der `level.dat` wird zu `world/`.
Eine alte Welt bleibt als `world.old-<zeit>` liegen. Dropbox-Links werden automatisch auf
Direkt-Download umgestellt. `/mc reset <name> confirm` setzt die Map wieder frisch ein –
praktisch für Parkour- oder Adventure-Maps.

Eigene Welt per Hand: nach `data/servers/<name>/world` kopieren,
`chown -R 1000:1000 data/servers/<name>`, dann `/mc create <name> …`.

### Vorlagen

```
/mc template save survival s1            # Einstellungen + Plugins/Configs von s1
/mc template save lobbyspiel s2 mitwelt  # inkl. Welt (s2 muss gestoppt sein)
/mc template create bau fabric 1.21.1 mode=creative modrinth=worldedit
/mc create neu template=survival         # Server aus Vorlage
/mc create neu2 template=survival ram=4G # Optionen überschreiben
```

Vorlagen liegen in `velocity/server/plugins/mcnet/templates/`. Im Lobby-Menü: Server
verwalten → **Vorlagen**, oder beim Server **Als Vorlage speichern**.

### Plugins & Mods

Im Lobby-Menü beim Server auf **Plugins / Mods**: installierte Jars (Klick entfernt sie),
**Auf Modrinth suchen** zeigt passende Treffer für Version und Loader, Klick installiert.
Danach den Server neu starten. Paper/Purpur bekommen Plugins, Fabric/NeoForge/Forge Mods.

### Zeitpläne

- **Immer an** (`/mc always <name> on`): Server schläft nie und wird nach Absturz oder
  Proxy-Neustart wieder hochgefahren. Zählt trotzdem gegen `maxrunning` und den RAM-Wächter.
- **Täglicher Neustart** (`/mc set restart 05:00`): 5 Minuten vorher Countdown im Chat,
  dann werden alle laufenden Server neu gestartet. Zeitzone aus `TZ` in `.env`.
- **Manuell** (`/mc restart <name> 60`): Countdown bei 5 min, 2 min, 60, 30, 10, 5…1 s.

## Discord

Ein eigener Bot (nur REST, keine Zusatzsoftware) spiegelt den Chat in beide Richtungen, meldet
Start, Schlafen, Absturz (mit Log-Auszug), Erstellen und Löschen und hält eine Status-Nachricht aktuell.
Konfiguration in `velocity/server/plugins/mcnet/discord.properties` (wird beim ersten Start angelegt),
danach im Spiel `/mc discord reload`. Im Developer Portal muss beim Bot **Message Content Intent**
eingeschaltet sein; der Bot braucht im Kanal: Kanal ansehen, Nachrichten senden, Nachrichtenverlauf
lesen, Links einbetten.

**Steuerung aus Discord:** Im Spiel `/mc link` eingeben, den 6-stelligen Code im Chat-Kanal als
`!link 123456` schicken. Verknüpfte Admins können dann `!start`, `!stop` und `!restart <server> [sek]`
nutzen. `!status` und `!help` gehen für alle, `!unlink` hebt die Verknüpfung auf.

## Web-Dashboard

Übersicht, Start/Stop/Neustart, „Immer an“, Live-Konsole mit RCON, Dateien (Browser, Editor,
Upload, Welt-Zip), Plugins/Mods, Vorlagen, Einstellungen, Whitelist und Admins – im Browser.
Es ist **nur über Tailscale** erreichbar (Docker gibt Port 8080 nur auf 127.0.0.1 frei).

**Einmalig auf dem Hetzner-Server:**

```bash
curl -fsSL https://tailscale.com/install.sh | sh
tailscale up --hostname mcnet          # Link im Browser öffnen und anmelden
tailscale serve --bg 8080              # HTTPS im Tailnet, überlebt Neustarts
```

`tailscale serve` zeigt die Adresse an, z. B. `https://mcnet.tail1234.ts.net`. Fragt es nach
HTTPS-Zertifikaten: den angezeigten Link öffnen, freigeben und den Befehl wiederholen. Die Adresse
in `.env` als `MCNET_WEB_URL=…` eintragen, dann `docker compose up -d`.

**Konto anlegen:** Im Spiel `/mc web` → Code (10 min gültig). Im Dashboard „Konto erstellen“,
Code und Passwort eingeben. Das Konto gehört zu deinem Minecraft-Namen; nur Admins bekommen eins,
und wer kein Admin mehr ist, kommt auch nicht mehr hinein. Passwort vergessen → erneut `/mc web`.
Konten verwalten: `/mc web list`, `/mc web remove <name>`.

Unten rechts im Dashboard gibt es ein Befehlsfeld für alle `/mc`-Befehle (ohne `/mc`).

## Homelab-Knoten

Große Server (z. B. Modpacks) können auf einem Rechner zu Hause laufen. Spieler verbinden sich
weiter über Hetzner; Velocity spricht den Knoten über Tailscale an.

**1. LXC auf Proxmox anlegen** (Debian 12/13, so viel RAM wie die Server zusammen brauchen,
z. B. 10 GB). Unter *Optionen → Features* `nesting` und `keyctl` aktivieren. Für Tailscale
in `/etc/pve/lxc/<ID>.conf` auf dem Proxmox-Host ergänzen, dann den Container neu starten:

```
lxc.cgroup2.devices.allow: c 10:200 rwm
lxc.mount.entry: /dev/net/tun dev/net/tun none bind,create=file
```

**2. Im LXC** denselben Einzeiler wie beim Hauptserver ausführen und **„2) Knoten“** wählen:

```bash
curl -fsSL https://raw.githubusercontent.com/FlorianOppermann/mcnet/main/get.sh | sudo bash
```

Der Installer fragt nach Name (z. B. `homelab`) und RAM-Budget, installiert Docker und Tailscale
(Link zum Anmelden erscheint) und startet die Docker-API **nur auf der Tailscale-IP**. Läuft er in
einem Proxmox-LXC oder einer VM, bietet er die [Proxmox-Steuerung](#proxmox-steuerung-knoten-nur-bei-bedarf-an)
gleich mit an. Am Ende zeigt er einen **Kopplungscode**.

**3. Auf dem Hauptserver** den angezeigten Befehl ausführen:

```bash
sudo mcnet node add mcnet-node:…
```

Der Befehl richtet bei Bedarf Tailscale ein, prüft, ob der Knoten erreichbar ist, und trägt ihn in
`velocity/server/plugins/mcnet/nodes.properties` ein. mcnet übernimmt ihn innerhalb von 30 Sekunden,
`/mc nodes` zeigt ihn an. Code verloren? Auf dem Knoten `mcnet node code`. Weitere Befehle auf dem
Hauptserver: `mcnet node list`, `sudo mcnet node remove <name>`. Auf dem Knoten selbst gibt es
`mcnet status`, `mcnet logs <server>` und `sudo mcnet update`.

**4. Server dort anlegen:** `/mc create atm10 modpack 1.21.1 pack=curseforge:all-the-mods-10 loader=neoforge ram=8G node=homelab`
– oder im Dashboard das Feld *Knoten* wählen. Alles andere (Start, Stop, Konsole, Dateien, Plugins,
Klonen, Zurücksetzen, Maps, Vorlagen) funktioniert wie auf Hetzner.

- `maxram` in `nodes.properties` ist das RAM-Budget auf dem Knoten; `maxrunning` gilt nur für Hetzner.
- Umziehen: `/mc move <server> homelab` bzw. `local` (Server gestoppt) – oder im Dashboard unter *Aktionen*.
- Fällt der Knoten aus (Strom, Internet), bleiben seine Server bekannt und gelten als gestoppt.
- **Sicherheit:** Die Docker-API des Knotens ist im ganzen Tailnet erreichbar. Wenn außer dir noch
  andere Geräte/Personen im Tailnet sind: per Tailscale-ACL nur dem Hetzner-Server Zugriff auf
  Port 2375 und 25600–25699 des Knotens geben.

### Proxmox-Steuerung (Knoten nur bei Bedarf an)

mcnet kann den Container des Knotens über die Proxmox-API starten, sobald jemand einen
Homelab-Server betreten will, und ihn herunterfahren, wenn dort 15 Minuten nichts läuft.

**Mit dem Installer (empfohlen):** Beim Einrichten des Knotens die Frage nach Proxmox mit Ja
beantworten. Der Installer zeigt einen kurzen Block für die **Shell des Proxmox-Hosts**
(Web-Oberfläche → Rechenzentrum → Host → Shell). Der legt ein API-Token an, gibt ihm nur das Recht,
diesen einen Container zu starten und zu stoppen, und gibt eine Zeile `MCNET-PVE|…` aus. Diese Zeile
im Installer einfügen – Token, Container-ID und Zertifikats-Fingerabdruck stecken dann im
Kopplungscode. Nachträglich: auf dem Knoten `sudo mcnet update --force --proxmox yes`.

**Hauptserver muss Proxmox erreichen** – über einen Tailscale-Subnet-Router im Heimnetz
(`tailscale set --advertise-routes=192.168.x.0/24` auf einem Gerät zu Hause, Route in der
Tailscale-Admin-Konsole freigeben). `mcnet node add` schaltet auf dem Hauptserver
`--accept-routes` ein und prüft die Verbindung. Ohne Route bleibt der Knoten einfach immer an.

**Von Hand** geht es weiterhin – in der Proxmox-Shell (113 = ID des Containers):

```bash
pveum user token add root@pam mcnet --privsep 1
pveum acl modify /vms/113 --tokens 'root@pam!mcnet' --roles PVEVMUser
openssl x509 -noout -fingerprint -sha256 -in /etc/pve/local/pveproxy-ssl.pem 2>/dev/null \
  || openssl x509 -noout -fingerprint -sha256 -in /etc/pve/local/pve-ssl.pem
```

und dann in `nodes.properties` ergänzen (wird nach dem Speichern automatisch übernommen):

```
homelab.proxmox=https://192.168.1.10:8006
homelab.proxmox.token=root@pam!mcnet=<value aus pveum>
homelab.proxmox.node=pve
homelab.proxmox.vmid=113
homelab.proxmox.fingerprint=<SHA256, z. B. AB:CD:…>
homelab.proxmox.idle=15
```

`idle=0` = nie automatisch ausschalten. Von Hand hochfahren: `/mc nodes wake homelab` oder im
Dashboard unter *Knoten*.

## Spieler-Server

Freigeschaltete Spieler dürfen eigene Server erstellen – standardmäßig **1 Server mit bis zu 3G**,
nur auf Hetzner, und zuerst **privat**.

```
/mc creators add Tom            # Tom freischalten
/mc creators limit 1 3G         # Kontingent für alle
```

Tom erstellt in der Lobby über *Server → Eigener Server* (oder `/mc create toms paper`). Mit
**Shift-Klick** auf seinen Server öffnet er das Verwaltungsmenü: Start/Stop, Neustart, Freunde
einladen, offen/privat, OP für sich, Löschen. Eingeladene Freunde kommen **auch ohne
Netzwerk-Whitelist** herein (aber nur in die Lobby und auf diesen Server). Admins sehen und
verwalten alle Server.

## Party & Einladungen

- `/party invite Tom` → Tom klickt *[Annehmen]*. Wechselt der Leiter den Server, kommt die Party
  automatisch mit (sofern sie dort rein darf). `/pc <text>` ist der Party-Chat.
- `/invite Ben` schickt Ben einen *[Beitreten]*-Link auf deinen aktuellen Server. Auf deinem
  eigenen privaten Server bekommt Ben damit gleichzeitig Zugang.

## Updates

mcnet prüft alle 6 Stunden, ob es neuere Versionen gibt, und meldet sie im Dashboard (gelbes
*Update*-Abzeichen) und auf Discord. Eingespielt wird nur auf Knopfdruck: im Dashboard beim Server
*Jetzt aktualisieren* oder `/mc update <server>`. Läuft der Server, wird er dafür kurz neu gestartet.

- **Paper, Purpur, Fabric mit fester Version** (z. B. `1.21.4`): Hinweis auf neue Minecraft-Versionen.
  Achtung: Eine Welt lässt sich nicht auf eine ältere Version zurückstellen.
- **Version `latest`**: aktualisiert sich beim Neustart ohnehin selbst. Welche Minecraft-Version gerade läuft, zeigen Dashboard, Lobby-Menü und `/mc list` als „latest (26.3)“ – mcnet fragt sie beim Start per Server-Ping ab.
- **Modpacks**: neue Server merken sich die Pack-Version, damit sie nicht unbemerkt springen.
  Modrinth-Packs funktionieren sofort; für CurseForge-Packs braucht mcnet einen eigenen
  (kostenlosen) API-Key von console.curseforge.com in `.env` als `MCNET_CF_API_KEY=…`. Ohne Key
  aktualisieren sich CurseForge-Packs wie bisher beim Neustart selbst.

## Leistung & Warnungen

Im Dashboard unter *Leistung* misst mcnet **jede Minute** für jeden laufenden Server TPS, Tick-Zeit
(Durchschnitt und 95 %), CPU, RAM, Spieler, Entities und – bei Paper/Purpur – geladene Chunks, dazu
CPU, RAM und Platte jedes Knotens. Ein Klick auf einen Server (oder der Reiter *Leistung* auf seiner
Seite) zeigt die Verläufe: 1 h, 6 h und 24 h minutengenau, 7 Tage als 10-Minuten-Mittel. Gespeichert
wird in `data/velocity/plugins/mcnet/perf/`.

Gemessen wird ohne Zusatz-Plugin über RCON mit `/tick query` (ab Minecraft 1.20.3), `/tps` und
`/mspt` (Paper) bzw. `/neoforge tps`. Fabric/Forge-Server **älter als 1.20.3** liefern nur Spieler,
Entities, CPU und RAM. Schlafende Server und Knoten werden nicht gemessen und nicht geweckt.

**Warnungen** erscheinen oben auf der Seite (mit Verlauf) und – pro Art einstellbar – im Discord-
Event-Kanal, jeweils mit Entwarnung. *Einstellungen* auf der Leistungs-Seite:

| Art | Standard |
|---|---|
| Lag | TPS unter 15 für 3 Minuten |
| Absturz / hängt | Server beendet sich unerwartet oder antwortet 3 Minuten nicht |
| RAM fast voll | Server ab 95 % seines Limits (3 Minuten), Knoten ab 95 % belegt |
| Platte fast voll | ab 90 % |

Dazu meldet mcnet weiterhin **Knoten offline** (gewolltes Herunterfahren über Proxmox nicht).

## Statistik & Bestenliste

Spielzeit pro Spieler und Server, Stoßzeiten (Wochentag × Uhrzeit) und die Tageshöchstwerte der
letzten 30 Tage stehen im Dashboard unter *Statistik*.

**Spielerstatistik aus den Welten:** Minecraft führt pro Spieler Buch (`world/stats`,
`world/advancements`, ab 26.x `world/players/…`). mcnet liest das alle 10 Minuten von den Servern,
die gelaufen sind (beim ersten Start einmal von allen), und macht daraus Ranglisten:

- Spielzeit, Mob-Kills, Spieler-Kills, Tode
- abgebaute Blöcke, davon Erze, platzierte Blöcke
- Strecke gesamt, zu Fuß, geschwommen, Elytra, Boot, geritten & gefahren
- Fortschritte (ohne Rezepte)

Jede Rangliste gibt es fürs **ganze Netzwerk** oder **pro Server**, **gesamt** oder für **diese Woche**
(ab Montag 0 Uhr). In der Woche, in der mcnet anfängt zu zählen, zählt „diese Woche“ erst ab dem
Update. Wird ein Server gelöscht, verschwinden auch seine Werte.

- **Dashboard** → *Statistik* → *Ranglisten*: Wert, Server und Zeitraum wählen, Klick auf einen
  Spieler zeigt sein Profil (alle Werte mit Platz, diese Woche, pro Server).
- **Öffentliche Seite** auf dem Karten-Port: `http://<adresse>:8100/stats/` – Ranglisten,
  Spitzenreiter und Profile für alle mit dem Link. Ausschalten im Dashboard oder mit
  `/mc stats public off`. Ohne Live-Karte (`MCNET_MAP_PORT=0`) gibt es die Seite nicht.
- **Im Spiel:** `/stats [spieler]`, `/stats top <wert> [server] [woche]` – Werte: spielzeit, kills,
  pvp, tode, abgebaut, erze, platziert, strecke, fuss, schwimmen, elytra, boot, reiten, fortschritte.
- **Bestenliste als Hologramm** in der Lobby: Admin-Menü → *Portale, NPCs & Orte* → *Bestenliste hier
  aufstellen* (Klick auf den Eintrag entfernt sie wieder). Sie wechselt jede Minute den Wert
  (Spielzeit, Kills, Blöcke, Strecke, Fortschritte …), abwechselnd gesamt und diese Woche.

## Wartungsmodus

```text
/mc maintenance on 18:00 Update auf 1.21.5   # ganzes Netzwerk bis 18 Uhr
/mc maintenance on 2h                        # für 2 Stunden
/mc maintenance survival on Umbau            # nur ein Server, bis auf Weiteres
/mc maintenance off  ·  /mc maintenance survival off
/mc maintenance                              # was ist gerade gesperrt?
```

- **Netzwerk:** Alle außer Admins und Moderatoren werden getrennt und kommen nicht mehr rein. In der
  Serverliste steht rot „Wartung“, die MOTD zeigt Uhrzeit und Grund.
- **Ein Server:** Spieler darauf landen in der Lobby; beitreten dürfen nur Admins und Moderatoren.
  Kompass, Hologramme und Dashboard zeigen „Wartung bis …“.
- Mit Zeitangabe endet die Wartung von selbst. Start und Ende gehen nach Discord.
- Auch per Klick: Admin-Menü → *Wartung* bzw. Server verwalten → Server → *Wartung*; im Dashboard
  unter *Moderation* und bei jedem Server unter *Aktionen*.

## Moderation

Strafen gelten im **ganzen Netzwerk** und überstehen Neustarts (`velocity/server/plugins/mcnet/moderation.json`).

| | |
|---|---|
| **Bann** | Spieler wird sofort getrennt und kommt bis Ablauf nicht mehr rein (Bildschirm mit Grund und Dauer). Geht auch für Spieler, die gerade offline sind oder noch nie da waren – der Bann greift beim ersten Login und merkt sich dann die UUID (Namensänderung hilft nicht). |
| **Stummschaltung** | Nichts mehr im Netzwerk-Chat, auf Discord, per `/msg`, `/r` und `/pc`. In der Lobby wird der Chat ganz geblockt. |
| **Kick** | trennt einen Online-Spieler mit Grund. |
| **Verwarnung** | Nachricht an den Spieler; wer offline ist, sieht sie beim nächsten Login. |
| **Reports** | `/report <spieler> <grund>` – alle online Teammitglieder bekommen eine Meldung mit [hin], [Verlauf] und [erledigt], dazu eine Nachricht auf Discord. Der Melder erfährt, wenn sein Report erledigt ist. Eine Minute Abstand zwischen zwei Reports. |

**Wer darf was:** Admins dürfen alles. **Moderatoren** (`/mc team add <spieler>`) dürfen bannen,
stummschalten, kicken, verwarnen und Reports bearbeiten, aber keine Server verwalten. Admins können
nicht bestraft werden, Moderatoren nur von Admins. Für alle anderen sind `/ban`, `/kick` usw.
unsichtbar – tippt ein Spieler sie trotzdem, landen sie beim Server, auf dem er gerade ist (z. B. das
normale `/kick` auf seinem eigenen Spieler-Server).

**Per Klick:** In der Lobby öffnet der Netherstern bei Moderatoren direkt das Moderations-Menü
(Online-Spieler → Verwarnen/Kicken/Stumm/Bannen/Verlauf/Hinspringen, Reports, aktive Strafen,
Offline-Spieler suchen). Im Dashboard gibt es dafür die Seite *Moderation*.

> **Grenze bei Stummschaltung:** Seit Minecraft 1.19.1 sind Chat-Nachrichten signiert. Velocity kann
> sie nicht verwerfen, ohne den Spieler zu trennen. Auf Spiel-Servern sehen deshalb Mitspieler
> **auf demselben Server** die Nachricht eines Stummen noch; ins übrige Netzwerk und nach Discord
> geht sie nicht. In der Lobby greift die Stummschaltung vollständig.

## Protokoll

Jede Änderung landet mit Zeit, Person und Quelle (*Spiel*, *Lobby-Menü*, *Dashboard*, *Discord*,
*Konsole*, *System*) im Protokoll: Server erstellen/starten/stoppen/löschen, Einstellungen, Whitelist,
Admins, Moderation, Wartung, Plugins, Dashboard-Anmeldungen, Konsolenbefehle und Dateiänderungen im
Dashboard. Reine Anzeigen (Listen, Infos) nicht.

- **Dashboard → Protokoll:** Suche, Filter nach Quelle, ältere Einträge nachladen.
- **Im Spiel:** `/mc log` (die letzten 12) oder `/mc log tom` (Suche). `/mc log <server>` zeigt wie
  bisher die Logs des Servers.
- Einträge bleiben **90 Tage** und werden dann automatisch gelöscht
  (`velocity/server/plugins/mcnet/audit.log`, eine Zeile pro Eintrag).

## Parkour

Strecken baust du komplett im Spiel: **Admin-Menü → Parkour**.

1. Auf den Block stellen, wo es losgehen soll → *Neue Strecke hier* → Name eingeben.
   Dort liegt jetzt eine goldene Druckplatte (Start).
2. Zu jedem Checkpoint laufen → *Checkpoint hier hinzufügen* (eiserne Druckplatte). Die Reihenfolge
   ist die Reihenfolge, in der du sie setzt.
3. Am Ende → *Ziel hier* (goldene Druckplatte).
4. Optional: *Bestenliste hier aufstellen* (Hologramm mit den Top 10) und *Sturzhöhe* (wer tiefer
   fällt, kommt zum letzten Checkpoint zurück; ohne Angabe 4 Blöcke unter dem tiefsten Punkt).

Liegt an einer Stelle schon ein Block (z. B. Teppich), zählt der Punkt trotzdem – es wird nur keine
Platte gesetzt. Über jeder Platte schwebt ein Schild („▶ Start“, „Checkpoint 2“, „🏁 Ziel“).

**Für Spieler:** Startplatte betreten → die Uhr läuft (Anzeige über der Hotbar), Doppelsprung ist aus.
Checkpoints müssen der Reihe nach erreicht werden. Sturz oder Wasser → zurück zum letzten Checkpoint.
In der Hotbar: *Zum Checkpoint*, *Neu starten*, *Aufgeben*. Im Ziel gibt es die Zeit und, wenn sie
besser ist, eine neue Bestzeit. Ein **neuer Strecken-Rekord** wird in der Lobby angesagt und auf
Discord gemeldet. Alle Strecken samt Rekorden: Kompass → *Parkour* oder `/parkour`. Teleport, Baumodus
oder Verlassen der Lobby beenden den Versuch.

Weitere Knöpfe pro Strecke: zum Start teleportieren, öffnen/schließen, Bestzeiten zurücksetzen,
letzten Checkpoint entfernen, Strecke löschen (nimmt die eigenen Druckplatten wieder weg).
Gespeichert in `data/lobby/plugins/mcnet-lobby/parkour.json`.

## Live-Karte

Eine Draufsicht jeder Welt im Browser – mit den Spielern, die sich live bewegen. Gebaut ohne Plugin
auf den Servern: mcnet liest die Welt-Dateien selbst. Das klappt deshalb auf **Paper, Purpur, Fabric,
NeoForge/Forge-Modpacks und Vanilla**, lokal wie auf dem Homelab-Knoten.

```text
/mc livemap survival on        # Karte einschalten (wird sofort im Hintergrund gemalt)
/mc livemap survival render    # komplett neu malen
/mc livemap survival off       # ausschalten, Zwischenspeicher löschen
/mc livemap survival info      # Fehlersuche: gefundene Welten, Regionen, Probe-Malen
/map                           # Link für alle Spieler (direkt zum aktuellen Server)
/map hide  ·  /map show        # sich auf der Karte verstecken / wieder zeigen
```

Auch per Klick: Admin-Menü → Server verwalten → Server → *Live-Karte*, im Dashboard unter
*Aktionen* und oben links über *Karte ↗*.

**Adresse:** `http://<deine-adresse>:8100/map/` – öffentlich, ohne Login, nur lesen. Gib in der
Hetzner-Firewall **TCP 8100** frei. Wer eine eigene Adresse davorsetzt (z. B. per Reverse-Proxy mit
HTTPS), trägt sie in der `.env` als `MCNET_MAP_URL=https://karte.example.de` ein – dann zeigt `/map`
diese an. `MAP_PORT` ändert den Port, `MCNET_MAP_PORT=0` in der Compose-Datei schaltet die Karte ab.

**Was man sieht:**
- Oberwelt, Nether (unter der Bedrock-Decke, damit man die Höhlen sieht), End und Dimensionen aus
  Mods (z. B. Twilight Forest). Verschieben, zoomen (Mausrad, +/−, zwei Finger), Koordinaten unten links.
- Blockfarben wie im Spiel samt Biom-Tönung für Gras, Laub und Wasser; Höhen werden schattiert,
  Wasser wird mit der Tiefe dunkler. Blöcke aus Mods bekommen eine Farbe nach ihrem Namen.
- Spieler (alle 3 Sekunden per RCON). Klick auf einen Namen in der Liste → die Karte folgt ihm,
  auch in andere Dimensionen. Bedrock-Spieler erscheinen mit Punkt vor dem Namen.
- Der Link enthält Server, Dimension, Position und Zoom – zum Teilen einfach kopieren.

**Wie aktuell?** Minecraft schreibt die Welt beim automatischen Speichern auf die Platte (etwa alle
5 Minuten). Neu Gebautes erscheint danach, sobald jemand die Stelle ansieht. mcnet malt nur Regionen
(512×512 Blöcke), die sich geändert haben. Die Bilder liegen auf Hetzner in
`velocity/server/plugins/mcnet/map-cache/`. Schläft der Homelab-Knoten, zeigt die Karte den letzten
Stand und weckt ihn **nicht** auf.

**Rechenlast:** Gemalt wird in einem einzigen Hintergrund-Thread mit niedriger Priorität. Beim
Einschalten wird die ganze Welt einmal gemalt – bei einer großen Modpack-Welt kann das eine Weile
dauern, die Server laufen dabei normal weiter. Deshalb hat Velocity jetzt 768 MB statt 512 MB RAM.

**Grenzen:** Welten ab **Minecraft 1.18**; ältere Chunks bleiben leer (die Karte weist darauf hin).
Keine 3D-Ansicht, keine Höhlen in der Oberwelt. Chunks, die Minecraft wegen ihrer Größe auslagert
(sehr selten, z. B. riesige Redstone-Maschinen), fehlen.

Die Blockfarben stammen aus [MCA Selector](https://github.com/Querz/mcaselector)
(© Querz, MIT-Lizenz, liegt dem Plugin bei).

## Bedrock-Crossplay

Spieler auf Handy, Konsole oder Windows-Bedrock können mitspielen (Geyser + Floodgate, ohne
Java-Konto):

```bash
cd /opt/mcnet && bash bedrock.sh
```

Das Skript lädt Geyser und Floodgate, stellt die Anmeldung auf Floodgate um und startet Velocity
neu. Bedrock-Spieler verbinden sich mit deiner Adresse auf **UDP-Port 19132** (bei einer
Hetzner-Firewall freigeben). Ihr Name beginnt mit einem Punkt, z. B. `.Steve` – so auch in
Whitelist und Befehlen. Bedrock geht auf Paper-, Purpur- und Vanilla-Servern, nicht auf Mod-Servern.
Aktualisieren: `bash bedrock.sh` erneut ausführen.

## Sprachen

mcnet spricht Deutsch und Englisch – im Spiel, in der Lobby, im Dashboard und auf den öffentlichen
Seiten (Karte, Statistik).

- **Spieler** bekommen automatisch die Sprache ihres Minecraft-Clients. Mit `/lang en`, `/lang de`
  stellen sie selbst um, `/lang auto` folgt wieder dem Client.
- **Dashboard:** unten links in der Seitenleiste pro Konto umstellbar, sonst gilt die Sprache des Browsers.
- **Netzwerk-Standard** (für alles ohne Spieler: Discord, Ereignisprotokoll, Warnungen, Hologramme):
  `MCNET_LANGUAGE` in der `.env` oder `/mc set language en` (zurück mit `reset`).

Alle Anzeigetexte liegen in `lang/<sprache>.properties` (je Plugin). Eine neue Sprache ist eine neue
Datei mit denselben Schlüsseln – siehe [CONTRIBUTING.md](CONTRIBUTING.md#languages).

## Konfiguration (`.env`)

| Variable | Standard | |
|---|---|---|
| `MCNET_ADMINS` | – | wer erstellen, stoppen und löschen darf |
| `MC_PORT` | 25565 | öffentlicher Port |
| `MCNET_MAX_RUNNING` | 2 | max. gleichzeitig laufende dynamische Server |
| `MCNET_DEFAULT_RAM` / `MCNET_MAX_RAM` | 2G / 4G | Heap pro Server; das Container-Limit liegt automatisch ca. 25 % darüber |
| `MCNET_IDLE_MINUTES` | 10 | leere Server schlafen legen (0 = nie) |
| `MCNET_START_TIMEOUT` | 600 | Sekunden, bis ein Start als fehlgeschlagen gilt |
| `MCNET_STOP_ON_SHUTDOWN` | true | laufende Server mitstoppen, wenn Velocity stoppt |
| `MCNET_CONNECT_DELAY` | 5 | Sekunden Wartezeit nach dem Start, bevor Spieler verbunden werden (für ViaVersion) |
| `MCNET_AUTO_OP` | true | Admins aus `MCNET_ADMINS` bekommen auf jedem Server automatisch OP |
| `MCNET_DYNAMIC_HEAP` | true | Spiel-Server starten mit ¼ des RAMs, wachsen nach Bedarf und geben freien Speicher zurück; das RAM-Budget rechnet mit dem echten Verbrauch. `false` = fester Heap wie früher |
| `VELOCITY_MEMORY` | 512m | Heap des Proxys (mit Bedrock setzt `mcnet bedrock` 768m) |
| `LOBBY_MEMORY` / `LOBBY_VIEW_DISTANCE` | 512M / 4 | Größe und Sichtweite der Lobby |
| `VELOCITY_VERSION` / `VELOCITY_BUILD_ID` | latest | Velocity-Version; `sudo mcnet velocity experimental` trägt den neuesten (auch experimentellen) Build ein |
| `MCNET_DIRECT_PORTS` | 25600-25619 | Ports für eigene Jars ohne Proxy-Unterstützung (Vanilla, Spigot, Forge …) |
| `MCNET_LANGUAGE` | de | Standardsprache des Netzwerks (`de`, `en`); im Spiel änderbar mit `/mc set language` |

**Versionen:** Seit 2026 zählt Minecraft nach Jahr: `26.1`, `26.2`, `26.3` … (ohne `1.` davor).
Ältere Versionen behalten das alte Schema (`1.21.4`).

**ViaVersion:** In `velocity/server/plugins/viaversion/config.yml` sollte
`velocity-ping-interval: 5` stehen (Standard 60), damit frisch gestartete Server sofort
mit jeder Client-Version erreichbar sind.

Nach Änderungen: `docker compose up -d`

**RAM-Wächter:** Vor jedem Start prüft mcnet den freien RAM des Servers. Bleibt nach dem Start weniger
als die Reserve (`/mc set reserve 512M`) frei, wird nicht gestartet – mit Meldung, wie viel fehlt.
RAM und CPU pro Server stehen in `/mc list`, `/mc info`, im Admin-Menü und in der Discord-Statusnachricht.
Stürzt ein Server wegen Speichermangel ab, sagt mcnet das ausdrücklich.

**Faustregel für den RAM:** Velocity (~0,6 GB), die Lobby (~1,3 GB) und Docker
selbst brauchen zusammen ungefähr 2,5 GB. Auf einem 8-GB-Server bleiben also etwa
2 Server mit je 2G übrig.

## Betrieb

```bash
mcnet logs                             # Proxy + mcnet-Plugin
docker compose logs -f velocity        # dasselbe von Hand
docker logs -f mcnet-<name>            # ein bestimmter Server
docker ps -a --filter label=mcnet.managed=true
docker compose pull && docker compose up -d   # Velocity/Lobby aktualisieren
```

**Backup:** Alles Wichtige liegt in `data/` (Welten) und `.env`.

**Aktualisieren:** `sudo mcnet update` (siehe [Installation](#installation-debianubuntu-arm-oder-x86)).
Von Hand geht es weiterhin: neues `mcnet-velocity.jar` nach `velocity/plugins/`, dann
`docker compose restart velocity`.

## Grenzen dieser Version

- **Modded-Clients (NeoForge/Forge)** können nicht aus der Vanilla-Lobby wechseln. Sie
  verbinden sich direkt über `<server>.<adresse>` (z. B. `delight.deinname.duckdns.org:25566`).
- **Fabric-Server** brauchen client-seitig keine Mods, solange du nur serverseitige
  Mods (Lithium usw.) installierst. Bei Content-Mods braucht der Client dieselben
  Mods.
- Ein Server mit einer **älteren Version als 1.13** geht mit Modern Forwarding nicht.
- Beim ersten Server einer Java-Generation lädt Docker das Image (~300 MB). Das
  dauert einmalig etwas länger.

## Selbst bauen

Gradle-Mehrprojekt (`common`, `proxy`, `lobby`), benötigt JDK 25 – alles andere lädt der Wrapper:

```bash
./gradlew build    # kompilieren + alle Tests
./gradlew dist     # build/dist/mcnet.zip (Installationspaket) und beide Plugin-Jars
./gradlew :proxy:dashboardDemo   # Dashboard mit Beispieldaten auf http://localhost:8099
```

Die Version steht in `gradle.properties`. Aufbau und Packages: siehe [README.md](README.md#project-layout),
Konventionen: [CONTRIBUTING.md](CONTRIBUTING.md).

## Sicherheit

- Velocity spricht Docker nur über `docker-socket-proxy` an, und zwar in einem
  internen Netz ohne Internet. Freigegeben sind nur Container- und Image-Endpunkte.
  Wer Velocity übernimmt, kann trotzdem Container starten. Halte Velocity und die
  Plugins also aktuell.
- Die Spieler-Server haben `online-mode=false` und sind nur über Velocity erreichbar
  (Modern Forwarding mit Secret). Exponiere ihre Ports niemals direkt.
