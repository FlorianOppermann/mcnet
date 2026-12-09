# Third-party notices

## MCA Selector – block and biome colours

`plugin/src/main/resources/map/blocks.txt` contains block and biome colours taken from the
colour tables of [MCA Selector](https://github.com/Querz/mcaselector) by Querz, licensed under the
MIT License. The full licence text ships alongside the data in
`plugin/src/main/resources/map/LICENSE-mcaselector.txt`.

## API stubs (compile time only)

`plugin/stubs/`, `lobby/stubs/` and `test/lobby-stubs/` contain minimal, hand-written declarations
that mirror the public APIs of [Velocity](https://github.com/PaperMC/Velocity),
[Paper](https://github.com/PaperMC/Paper)/Bukkit, [Adventure](https://github.com/KyoriPowered/adventure)
and [SLF4J](https://www.slf4j.org/). They exist only so the plugins can be compiled without a build
tool or network access. They are **not** packaged into the plugin jars – at runtime the server
provides the real classes.

## Runtime software (not included)

mcnet starts and manages, but does not contain: Velocity, Paper, the
[itzg/minecraft-server](https://github.com/itzg/docker-minecraft-server) Docker image, Geyser/Floodgate
and Minecraft itself. Each comes with its own licence; Minecraft requires accepting the
[Minecraft EULA](https://www.minecraft.net/eula).
