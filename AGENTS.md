# AGENTS.md

Spigradle: a Gradle plugin for developing Spigot, BungeeCord and NukkitX plugins.

- `core`: what Spigradle does without Gradle
- `gradle-plugin`: the tasks and the extensions
- `scenario`: lets an AI playtest plugins on a real server and a real client, see its [AGENTS.md](scenario/AGENTS.md)
- `catalog`: the version catalogs
- `intellij-plugin`: the plugin for IntelliJ IDEA

## Commands
- Build without tests: `./gradlew assemble`
- Test: `./gradlew test` (publishes the catalogs it needs by itself; no `publishToMavenLocal`)
- Regenerate docs: `./gradlew updateTemplateDocs`

## Rules
- `README.md` and most of `docs/*.md` are generated. Edit `docs/root-templates/` or `docs/templates/`, then run `updateTemplateDocs`.
- Start new source files with the copyright header in `CONTRIBUTING.md`, using the current year.
- After changing `libs.versions.toml`, check the hardcoded versions in `build-logic/docs/src/main/kotlin/spigradle-docs.gradle.kts`.

## Easy to get wrong
- `debugSpigot { }` is an extension, not a task. The task is `debug${ProjectName}`.
- `SpigotExtension.load` is a `Property<String>` (`"STARTUP"` or `"POSTWORLD"`); the `Load` enum was removed.
- The `paper` and `paper-base` plugins exist in code but are not released.
- The folders `core`, `catalog/*` and `scenario/*` have short names, but their projects are `spigradle-core`, `*-catalog` and `scenario-*`: Gradle silently drops one of two projects with the same group and name.
- `spigradle-core` must not use Gradle, and what is public there is only for the other modules. `scenario/*` must not use `gradle-plugin`, which bundles their jars.
