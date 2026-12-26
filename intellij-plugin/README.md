# Spigradle IntelliJ plugin

<!-- Plugin description -->
Tools for Minecraft plugins built with [Spigradle](https://github.com/typst-io/spigradle):

- **New Project wizard**: a *Spigradle* generator for Paper, BungeeCord and NukkitX plugins. The platform versions,
  Spigradle, the version catalogs and the typst-io libraries are read from their repositories, so the newest release
  is always offered.
- **bukkit-view preview**: in projects that use [typst-io/view](https://github.com/typst-io/view), every function
  returning a `ChestView` gets a gutter icon. Clicking it builds the project with Gradle, runs the function on
  [MockBukkit](https://github.com/MockBukkit/MockBukkit) and draws the GUI in the *Bukkit View* tool window with the
  game's item textures. The buttons can be clicked to try the view's actions. Parameters and the services of the
  function's class are filled in with sample values, which can be changed in the tool window.
<!-- Plugin description end -->

## New Project wizard

*File | New | Project… | Spigradle* asks for:

| Field                        | Notes                                                                                                                       |
|------------------------------|-----------------------------------------------------------------------------------------------------------------------------|
| Platform                     | Paper (the Spigradle `spigot` plugin with `paper-api`), BungeeCord or NukkitX                                               |
| Version                      | Paper from `fill.papermc.io` (pre-releases optional), BungeeCord from Maven Central (+ snapshots), NukkitX from opencollab |
| Spigradle                    | Versions of `io.typst.spigradle` on the Gradle Plugin Portal                                                                |
| Language, JDK                | Java or Kotlin; the Java toolchain follows the game version (Paper's `java.version.minimum`)                               |
| Main class                   | Derived from the group and artifact IDs                                                                                     |
| typst-io libraries (Paper)   | command, view, inventory, bukkit-serialization; hover for requirements, options needing a newer Java or Kotlin are disabled |
| Debug server (Paper)         | `debugSpigot { version; eula }` and the idea-ext Run/Debug configurations                                                   |
| Sample code, Git             | a command and, with the view library, a `MenuView` that can be previewed                                                    |
| Plugin description           | collapsed by default: description, authors, website, depend, softdepend, `api-version` (Paper) or `api` (NukkitX)          |

The generated build uses the Kotlin DSL and the typst-io version catalogs (`spigots`, `bungees`, `nukkits`, `commons`),
with the picked versions set through `version(...)` in `settings.gradle.kts`. On Paper the libraries go to
`compileOnlySpigot`, so the server downloads them through `plugin.yml` `libraries`. On BungeeCord and NukkitX the Kotlin
runtime is shaded and relocated instead.

Version lists are cached for 30 minutes, and the last good response is kept, so the wizard also works offline.
*Settings | Tools | Spigradle | Refresh Version Lists* clears the cache.

## bukkit-view preview

1. The gutter icon appears once `io.typst.view.ChestView` is on the project's classpath.
2. The IDE runs the `spigradleViewPreview` task, which an init script adds only for this build
   ([spigradle-preview.init.gradle](src/main/resources/preview/spigradle-preview.init.gradle)). It compiles the source
   set and resolves its classpath. It also resolves the MockBukkit artifact closest to the project's Minecraft version,
   together with the `paper-api` that MockBukkit was built for, read from its manifest, and Mockito.
3. A separate JVM ([previewRunner](src/previewRunner/java)), using the project's toolchain, starts MockBukkit, makes up
   the arguments and calls the function. It reports the slots as JSON lines on stdout and takes `click`, `close`,
   `reopen`, `set` and `reset` commands on stdin.
4. The tool window draws the chest with `generic_54.png`, the item models and textures, and the game font. These are
   extracted from the official client jar, which is downloaded from Mojang once per version into the IDE system
   directory. No Mojang assets are shipped with the plugin. Turn this off in the settings to get the same layout drawn
   procedurally.

Left, right, shift and middle clicks and `Q` / `Ctrl+Q` (drop) are sent to the view. Chat messages to the player and
the server output appear under the chest.

### Arguments

A function may take parameters and may belong to a class that needs services, such as
`class ShopMenu(plugin, messenger, wallet)` with a `private fun view(player: Player, tab: Tab, page: Int)`. Each value
comes from the first of these that works:

1. a default argument in the Kotlin source, and `null` for nullable parameters of the function
2. the MockBukkit server: the player, a world, a plugin, the scheduler
3. a sample: `false`, `1`, the first enum constant, the name of a string parameter, three elements for a collection
4. the type's own constructor, with arguments made the same way; services are shared between the classes that need them
5. a mock, whose methods return values made the same way when they are called

When the function throws, a service the exception came from is replaced by a mock, then other samples are tried one at a
time, for example the chest sizes for a number. The log says what was changed and why.

The *Arguments* tree under the chest shows the values. Enter, `F2` or a double click changes one and opens the view
again, `Delete` goes back to the sample. Collections are changed by their number of elements. The changes are kept in
the workspace file for each function. A value with a meaning only the project knows, such as the ID of an existing
entry, has to be entered there.

Mocking classes needs Java 11 or newer; on older versions only interfaces are mocked. Constructors and methods of the
project's classes really run, in the preview's own process.

## Development

Run the tasks in the root directory of the repository. The version is `intellij.plugin.version` in the root
[gradle.properties](../gradle.properties).

| Task                                               | What it does                                                           |
|----------------------------------------------------|------------------------------------------------------------------------|
| `./gradlew :intellij-plugin:runIde`                | Starts an IDE with the plugin                                          |
| `./gradlew :intellij-plugin:test`                  | Unit and light platform tests, including a wizard smoke test (network) |
| `./gradlew :intellij-plugin:buildPlugin`           | Builds the plugin zip; the preview runner jar is packed into it        |
| `./gradlew :intellij-plugin:verifyPluginStructure` | Checks the plugin descriptor                                           |

`SpigradleProjectTemplateTest` writes the generated sample projects to `build/template-samples`, where they can be
built by hand. `ChestViewSnapshotTest` renders a runner output to PNG when it is given extracted assets:

```shell
./gradlew :intellij-plugin:test --tests '*ChestViewSnapshotTest' \
  -Pspigradle.snapshot.assets=<dir with items/, models/, textures/> \
  -Pspigradle.snapshot.view=<file with a runner render line> \
  -Pspigradle.snapshot.out=<png>
```

Sources:

```
src/main/kotlin/io/typst/spigradle/intellij/
├── wizard/     New Project generator, steps and the project template
├── versions/   Remote version lookups and their parsers
├── preview/    Gutter icon, Gradle build, runner process, tool window
│   └── render/ Mojang asset cache, item model resolver, software renderer, font
└── settings/   Settings page
src/previewRunner/java/   The runner (Java 8, reflection only): TargetFunction calls the function, ValueFactory makes
                          up its arguments
```
