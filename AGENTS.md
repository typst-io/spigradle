# AGENTS.md

Spigradle: a Gradle plugin for developing Paper, BungeeCord and NukkitX plugins.

- `core`: what Spigradle does without Gradle
- `gradle-plugin`: the tasks and the extensions
- `scenario`: lets an AI playtest plugins on a real server and a real client, see its [AGENTS.md](scenario/AGENTS.md)
- `catalog`: the version catalogs
- `intellij-plugin`: the plugin for IntelliJ IDEA

## Commands
- Build without tests: `./gradlew assemble`
- Test: `./gradlew test` (publishes the catalogs it needs by itself; no `publishToMavenLocal`)
- Update the versions in the docs: `./gradlew updateDocVersions` (`check` fails if they are outdated)
- Release: see "Release" in `CONTRIBUTING.md`

## Rules
- Edit `README.md` and `docs/*.md` directly. Never edit a version in them by hand, `updateDocVersions` finds it by the coordinates in front of it.
- Never edit `catalog.*.version` in `gradle.properties` by hand, `updateCatalogVersion` compares the catalog with the published one.
- Start new source files with the copyright header in `CONTRIBUTING.md`, using the current year.

## Easy to get wrong
- `paperRun { }` is an extension, and `runPaper` is the task that starts the debug server. Extensions start with `paper`, tasks with a verb.
- `./gradlew runPaper` starts one server even if several projects have the task, see `SingleRun`. Test it with tasks whose actions are replaced, the real one opens a window.
- Don't name a configuration `paperCompileOnly` or `paperRuntimeOnly`: Gradle creates those for a source set named `paper`, and the build fails if they exist.
- `PaperExtension.load` is a `Property<String>` (`"STARTUP"` or `"POSTWORLD"`); the `Load` enum was removed.
- The `paper` plugin always generates `plugin.yml`, and `paper-plugin.yml` only if an option that only it has is set (`PaperExtension.hasPaperPluginOptions`). Paper ignores `plugin.yml` if the jar has both, so generating both for everyone would break every plugin with `commands`.
- `settings.gradle.kts` uses the released `spigot-catalog` on purpose: `scenario-paper` is built with a released Spigradle.
- The folders `core`, `catalog/*` and `scenario/*` have short names, but their projects are `spigradle-core`, `*-catalog` and `scenario-*`: Gradle silently drops one of two projects with the same group and name.
- `spigradle-core` must not use Gradle, and what is public there is only for the other modules. `scenario/*` must not use `gradle-plugin`, which bundles their jars.
