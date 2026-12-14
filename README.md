# mcnet – Minecraft servers on the go

[![Build & test](https://github.com/FlorianOppermann/mcnet/actions/workflows/ci.yml/badge.svg)](https://github.com/FlorianOppermann/mcnet/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/license-MIT-green.svg)](LICENSE)

mcnet turns one Linux box into a small Minecraft network for you and your friends. Players join a
lobby, and from there anyone allowed can spin up a new server – any version, Paper, Purpur, Fabric,
NeoForge/Forge or a whole CurseForge/Modrinth modpack – with a single command or a click in a menu.
Servers fall asleep when empty and wake up again when someone wants to join.

```
Players ──► Velocity (25565) ──► Lobby (Paper)
               │  + mcnet plugin            + mcnet-lobby plugin
               │  + ViaVersion/ViaBackwards
               ▼
         docker-socket-proxy ──► Docker ──► mcnet-<name>   (itzg/minecraft-server)
                     └──► Tailscale ──► second Docker host (e.g. a Proxmox container at home)
```

> The full user guide is in German: **[README.de.md](README.de.md)**. This page is the short English
> overview.

## Features

- **Servers on demand** – `/mc create survival paper 1.21.4` or a dialog in the lobby. The
  [itzg/minecraft-server](https://github.com/itzg/docker-minecraft-server) image downloads the right
  server software and Java version. Configuration lives in Docker labels; there is no database.
- **Sleep mode** – empty servers stop after a few minutes and start again on join. "Always on"
  servers, scheduled daily restarts, limits for RAM and running servers.
- **Modpacks & mods** – CurseForge/Modrinth packs, taking over existing servers, plugin/mod search
  and install from Modrinth, templates, cloning, world reset, maps from a zip link, update checks.
- **Your own server jar** – upload any jar in the dashboard or pass a link (`/mc create x custom
  jar=https://…`). Paper/Purpur/Fabric jars run behind the proxy as usual; vanilla, Spigot or Forge
  jars get their own port for direct connections. Paper experimental builds via `channel=experimental`.
- **Player statistics** from the worlds (kills, deaths, blocks mined/placed, ores, distances, advancements,
  playtime) – leaderboards per server or network-wide, all-time or this week, in the dashboard, on a
  public page (`:8100/stats/`), in game (`/stats`, `/stats top kills week`) and as a rotating lobby hologram.
- **Modpack creator** (dashboard) – build a Fabric/NeoForge/Forge pack from Modrinth (dependencies and
  client/server side handled), upload configs, apply it to the server and hand players a `.mrpack`
  via a secret link for Prism Launcher or the Modrinth App.
- **Plugin/mod packs** – toggle bundles per server (performance, comfort & permissions, building &
  protection, or your own); mcnet picks the right plugin or mod for the platform and version, caches it
  and keeps it up to date on every start.
- **Bundled server plugins** – `admin`: an in-game `/admin` menu (game rules, view and edit inventories,
  heal, game mode, player and custom heads, any enchantment on any item up to level 255) and `economy`:
  the successor of SimpleEconomy (`/money`, `/pay`, `/baltop`, `/eco`, Vault via VaultUnlocked). Both ship
  inside the Velocity jar and are switched on per server like any pack (Paper/Purpur 1.21+).
- **Game rules everywhere** – difficulty, time, weather, sleeping percentage, random tick speed, keep
  inventory and more for any running server (also vanilla/Fabric and modpacks) via RCON: dashboard tab,
  lobby menu or `/mc rules <server>`; old and new (1.21.11+) rule names are handled automatically.
- **Backups** – manual or scheduled (`/mc backups schedule 04:30`), hot backups of running servers,
  last 3 kept per server, optionally collected on a dedicated backup node; restore with one click.
- **World pre-generation** – `pregen=<radius>` (optionally `border=true`) installs Chunky, generates
  the world after the first start and keeps the server locked until it is done.
- **Lobby plugin** – server selector, admin menus, NPCs and portals with live holograms, warps,
  parkour courses with timing and leaderboards, protection, sidebar and tab list.
- **Web dashboard** (reachable only via Tailscale) – servers, console, file manager, plugins,
  statistics, moderation, audit log, nodes and a **performance page**: TPS, tick time, CPU, RAM,
  players, chunks and entities per minute, 7 days of history, alerts.
- **Live map** – a public, read-only top-down map per server (overworld, Nether, End) with player
  positions, rendered straight from the region files (no extra plugin on the game servers).
- **Multiple hosts** – a second Docker host over Tailscale, optionally powered on and off through
  Proxmox; move servers between hosts.
- **Community tools** – network-wide chat, `/msg`, parties, invites, player-owned servers,
  Bedrock crossplay via Geyser/Floodgate, Discord bridge (chat, events, admin commands).
- **German and English** – every text in game, in the lobby, in the dashboard and on the public pages.
  Players get their client's language (or choose with `/lang`), dashboard users pick theirs per account,
  and `MCNET_LANGUAGE` / `/mc set language` sets the network default for Discord, events and alerts.
  More languages are one `lang/<code>.properties` file each (see [CONTRIBUTING.md](CONTRIBUTING.md#languages)).
- **Moderation** – moderator role, bans, mutes, kicks, warnings, reports, maintenance mode for the
  whole network or single servers, and an audit log of who did what (90 days).

## Requirements

- Debian/Ubuntu (ARM64 or x86-64) with Docker, or the install script installs it
- TCP 25565 open; RAM depends on how many servers you run at once
- Optional: Tailscale (dashboard, second host), a Discord bot, a CurseForge API key

## Install

On a Debian/Ubuntu server, as root:

```bash
curl -fsSL https://raw.githubusercontent.com/FlorianOppermann/mcnet/main/get.sh | sudo bash
```

The installer downloads the latest release to `/opt/mcnet`, installs Docker if needed and asks a
few questions (admin Minecraft name, port, RAM per server, how many servers may run at once, time
zone) with suggestions based on the machine's RAM. Optionally it opens the ports in `ufw` and sets up
Tailscale plus the web dashboard. Open TCP 25565 and TCP 8100 (live map) in your cloud firewall.

It first asks whether the machine becomes the **main server** (proxy and lobby, players connect
here) or a **node** – an extra machine, e.g. a Proxmox container at home, that runs game servers for
an existing main server. A node ends with a pairing code; run `sudo mcnet node add <code>` on the main
server and the node is connected (optionally including Proxmox power control).

Unattended:

```bash
curl -fsSL https://raw.githubusercontent.com/FlorianOppermann/mcnet/main/get.sh \
  | sudo bash -s -- --role main --admin YourName --port 25565 --max-ram 4G --yes
```

Afterwards the `mcnet` command manages the installation:

```bash
mcnet status            # proxy, lobby and game servers
sudo mcnet update       # latest release – worlds, .env and settings stay
mcnet logs [velocity|lobby|<server>]
sudo mcnet dashboard    # Tailscale + web dashboard
sudo mcnet node add <code>   # connect a node
sudo mcnet uninstall    # remove mcnet (offers a backup)
mcnet help
```

After the install, a **setup wizard** guides you through four steps – first server, rules & limits,
lobby design and extras (dashboard, Discord, Bedrock, live map). It opens when you join the lobby as
admin (`/mc setup`) and shows the same progress in the dashboard under *Einrichtung*.

`sudo mcnet uninstall` removes mcnet again – it asks first, offers a backup of all worlds and
settings, and keeps Docker and Tailscale unless you say otherwise.

The installer speaks German or English depending on the system locale (`--lang de|en`).
All features are described in [README.de.md](README.de.md).

## Build from source

The project is a Gradle multi-project build. JDK 25 is required (Velocity 4 and Paper 26 run on
Java 25); the Gradle wrapper downloads everything else.

```bash
./gradlew build    # compile + all tests
./gradlew dist     # → build/dist/mcnet.zip (install bundle), plus
                   #   proxy/build/libs/mcnet-velocity.jar and lobby/build/libs/mcnet-lobby.jar
./gradlew :proxy:dashboardDemo   # dashboard with sample data on http://localhost:8099
```

The version lives in `gradle.properties`. The tests (JUnit 5) run against an in-process fake Docker
API, fake RCON/HTTP servers and Velocity/Bukkit fakes, and cover the server lifecycle, nodes, the
dashboard API, moderation, backups, plugin packs, the modpack creator, player statistics, the live
map renderer, the performance monitor and the lobby parkour. No Docker or Minecraft server needed.
Pushes and pull requests are built by GitHub Actions; *Actions → Release → Run workflow* publishes
a release.

## Project layout

| Path | Contents |
|---|---|
| `common/` | Code shared by all plugins (JSON, texts, game rule table), embedded into each jar |
| `proxy/` | Velocity plugin – the brain of mcnet (see packages below) |
| `proxy/src/main/resources/web`, `…/map`, `…/stats` | Dashboard, live map and public statistics pages (plain JS, no build step) |
| `lobby/` | Paper plugin for the lobby: menus, dialogs, NPCs, portals, parkour |
| `admin/` | Paper plugin for game servers: `/admin` menu (bundled, pack `admin`) |
| `economy/` | Paper plugin for game servers: money and Vault (bundled, pack `economy`) |
| `deploy/` | `docker-compose.yml`, `install.sh`, the `mcnet` command, node/import/Bedrock scripts, Velocity config |
| `get.sh` | One-line installer/updater (downloads the latest release) |

Packages of the Velocity plugin (`de.oppermann.mcnet.*`):

| Package | Responsibility |
|---|---|
| (root) | `McNetPlugin` – wiring, events, scheduled ticks |
| `server` | `ServerManager` (registry, sync, nodes) and its parts: `ServerCreator`, `ServerLifecycle`, `ConnectionRouter`, `ServerScheduler`, `ContainerSpecs`, `WorldOperations`, `PluginOperations`, `PregenService`, `UpdateService`, `HealthWatch`, `ServerMover`, `ServerAccess` |
| `command` | `/mc` dispatch and permissions (`McCommand`), command groups (`ServerCommands`, `ServerAdminCommands`, `BackupCommands`, `NetworkCommands`, `MapCommands`, `StatsCommands`), `CommandHelp`, `TabCompletion` |
| `web` | Small HTTP server (`HttpCodec`, `WebRequest`, `WebResponse`), dashboard routing (`Web`) and API groups |
| `node` | Nodes (local, remote over Tailscale), Proxmox power control, file access |
| `docker` | Docker Engine API client |
| `backup`, `content` | Backups; plugin packs, modpack creator (`ModpackCreator`, `MrpackExport`, `ModrinthModpackApi`), plugin browser |
| `map` | Live map: region renderer, block colours, tiles |
| `stats` | Playtime (`PlaytimeStats`) and world statistics (`GameStats`, `StatsFiles`, `Metrics`, `GameStatsWeb`) |
| `monitor` | Performance monitor: sampling (`PerformanceMonitor`), `MetricSeries`, `MetricParsers`, `AlertCenter`, `MonitorViews` |
| `moderation`, `social`, `discord`, `lobby` | Moderation and audit log, chat and parties, Discord bot, lobby bridge |
| `state`, `config`, `util` | Persistent network state, settings and setup assistant, helpers |

## Security notes

- Velocity is the only public entry point; game servers get no public ports (except optional
  direct addresses for modded clients).
- Docker is reached through a socket proxy; the dashboard is meant for your tailnet only and uses
  accounts bound to Minecraft names via one-time codes.
- Never commit `.env`, `discord.properties`, `web-accounts.json`, `state.json` or other files from
  `data/` – the `.gitignore` already excludes them.

## License

[MIT](LICENSE) © 2026 Florian Oppermann. Block colours for the live map come from
[MCA Selector](https://github.com/Querz/mcaselector) (MIT); see
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). Minecraft is a trademark of Mojang/Microsoft;
this project is not affiliated with them.
