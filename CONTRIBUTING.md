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
| `common` | Dependency-free code shared by both plugins; embedded into both jars |
| `proxy` | Velocity plugin (`compileOnly` velocity-api, plugin descriptor generated from `@Plugin`) |
| `lobby` | Paper plugin (`compileOnly` paper-api, `plugin.yml` gets the version at build time) |

Dependency versions live in `gradle/libs.versions.toml`.

## Code conventions

- Java 25 language level, Google Java Style with 2-space indent and a 120 column limit.
- One responsibility per class. `ServerManager`, `McCommand`, `Web` and `Menus` are deliberately thin
  coordinators; new behaviour goes into the focused collaborators next to them (e.g. a new `/mc`
  sub-command into the matching `*Commands` class, a new dashboard endpoint into an `*Api` class).
- Keep the API surface small: package-private by default, `public` only for what other packages use.
- Fields first, then constructors, then methods. No wildcard imports in production code.
- User-facing texts (chat, dashboard, Discord) and code comments are German; identifiers are English.
- Errors that the user caused are `UserException` with a German message; everything else is logged.
- No new runtime dependencies – the plugins rely only on what Velocity and Paper ship.

## Tests

- JUnit 5, one test class per topic in the package of the code under test.
- Velocity, Bukkit, Docker, RCON and HTTP are replaced by fakes (`proxy/src/test/java/.../testsupport`);
  tests never need Docker, a Minecraft server or the network.
- Each test class runs in its own JVM (`forkEvery = 1`) because the fakes keep static state.

## Commits

Small, focused commits with a conventional prefix (`feat:`, `fix:`, `refactor:`, `test:`, `build:`,
`docs:`). Never commit secrets: `.env`, `discord.properties`, `web-accounts.json`, `state.json`.
