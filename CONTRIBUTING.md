# Contributing to mcnet

## Build and test

```bash
./gradlew build                  # compile (warnings are errors) + all JUnit tests
./gradlew dist                   # install bundle build/dist/mcnet.zip
./gradlew :proxy:dashboardDemo   # dashboard with sample data on http://localhost:8099
```

JDK 25 is required. Every push is built by GitHub Actions (`.github/workflows/ci.yml`);
*Actions → Release → Run workflow* publishes `v<version>` from `gradle.properties`.

## Modules

| Module | Purpose |
|---|---|
| `common` | Dependency-free code shared by all plugins (Java 21); embedded into each jar |
| `proxy` | Velocity plugin (`compileOnly` velocity-api, plugin descriptor generated from `@Plugin`) |
| `lobby` | Paper plugin (`compileOnly` paper-api, `plugin.yml` gets the version at build time) |
| `admin`, `economy` | Paper plugins for game servers, built against the oldest supported Paper (1.21.8, Java 21) and bundled into the Velocity jar (`bundled/mcnet-*.jar`); the packs `admin` and `economy` install them |

Dependency versions live in `gradle/libs.versions.toml`.

## Code conventions

- Java 25 language level, Google Java Style with 2-space indent and a 120 column limit.
- One responsibility per class. `ServerManager`, `McCommand`, `Web` and `Menus` are deliberately thin
  coordinators; new behaviour goes into the focused collaborators next to them (e.g. a new `/mc`
  sub-command into the matching `*Commands` class, a new dashboard endpoint into an `*Api` class).
- Keep the API surface small: package-private by default, `public` only for what other packages use.
- Fields first, then constructors, then methods. No wildcard imports in production code.
- User-facing texts (chat, lobby, dashboard, Discord) live in language files, never as literals in code
  (see [Languages](#languages)). Code comments and log messages are German; identifiers are English.
- Errors that the user caused are `UserException` with a translated message; everything else is logged.
- No new runtime dependencies – the plugins rely only on what Velocity and Paper ship.

## Languages

Every display text lives in `lang/<code>.properties` (UTF-8) – `proxy/src/main/resources/lang/` for
chat, Discord, the dashboard (`dash.*`) and the public pages (`pub.*`), `lobby/src/main/resources/lang/`
for the lobby. German (`de`) is the source language.

- Java: `I18n.tr("servercommands.starte", "name", s.name)` with `Starte {name} …` in the file.
  Placeholders are named, values are passed as name/value pairs.
- Dashboard and public pages: `tx('dash.key', { name })`; static HTML uses `data-i18n="pub.key"`.
- Keys are `<area>.<what>`, lower case with `_`, e.g. `servercommands.server_gibt_es_nicht`.
- The language comes from whoever triggered the code (player, dashboard login) – `Languages.run`,
  `I18n.with` and `I18n.carrying` keep it across threads. Texts for everyone (Discord, events, alerts,
  holograms) use `I18n.shared(() -> …)` and are always in the network default.
- Strings that only look like text (brand names, command aliases, data written to files) get a
  `// i18n-ignore` comment at the end of the line.

**Adding a language:** copy both `de.properties` files to `<code>.properties` (e.g. `fr`), translate
the values and keep keys, placeholders (`{name}`) and MiniMessage tags. Nothing else needs to change –
the plugins pick up every file in `lang/`, and players get it automatically from their client.

`./gradlew build` checks the files (`LanguageFilesTest`): every language has every key with the same
placeholders, and every key used in Java, JavaScript or HTML exists. A missing translation fails the
build.

## Tests

- JUnit 5, one test class per topic in the package of the code under test.
- Velocity, Bukkit, Docker, RCON and HTTP are replaced by fakes (`proxy/src/test/java/.../testsupport`);
  tests never need Docker, a Minecraft server or the network.
- Each test class runs in its own JVM (`forkEvery = 1`) because the fakes keep static state.

## Commits

Small, focused commits with a conventional prefix (`feat:`, `fix:`, `refactor:`, `test:`, `build:`,
`docs:`). Never commit secrets: `.env`, `discord.properties`, `web-accounts.json`, `state.json`.
