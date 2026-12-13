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

Only a JDK 21 is needed – no Gradle or Maven. Both plugins compile against small hand-written API
stubs (`plugin/stubs`, `lobby/stubs`) that are not packaged; at runtime Velocity and Paper provide
the real classes.

```bash
./plugin/build.sh      # → plugin/build/mcnet-velocity.jar
./lobby/build.sh       # → lobby/build/mcnet-lobby.jar
./package.sh           # both + install bundle → dist/mcnet.zip
bash test/run-all.sh   # all self-tests (no Docker or network needed)
```

The tests run against an in-process fake Docker API, fake RCON and fake HTTP servers and cover the
server lifecycle, nodes, the dashboard API, moderation, the live map renderer and the performance
monitor.

## Project layout

| Path | Contents |
|---|---|
| `plugin/` | Velocity plugin: server manager, commands, dashboard, Discord, live map, monitor |
| `plugin/src/main/resources/web`, `…/map` | Dashboard and map front-ends (plain JS, no build step) |
| `lobby/` | Paper plugin for the lobby: menus, dialogs, NPCs, portals, parkour |
| `get.sh` | One-line installer/updater (downloads the latest release) |
| `deploy/` | `docker-compose.yml`, `install.sh`, the `mcnet` command, node/import/Bedrock scripts, Velocity config |
| `test/` | Self-tests, lobby test, demo launchers |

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
