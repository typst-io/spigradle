# AGENTS.md

Spigradle: a Gradle plugin for developing Spigot, BungeeCord and NukkitX plugins.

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
- MCP `2026-07-28` has no `initialize` and no sessions: every request has its version in `_meta`, and state between calls needs an explicit cursor. `mcp-server` supports only this version.
