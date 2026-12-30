# Contributing

## Classes

Please start all classes with the following copyright header:

```
/*
 * Copyright (c) $today.year Spigradle contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
```

If you use IntelliJ IDEA, the IDE can automatically append this header, as long as the [.idea](.idea) directory is shared in the GitHub repository.

## Terminology

[Included build](https://docs.gradle.org/current/userguide/composite_builds.html#included_build_declaring_substitutions): An included build is a separate Gradle build that is included into another build (forming a composite build).

[Version Catalog](https://docs.gradle.org/current/userguide/version_catalogs.html): libs.versions.toml with Kotlin DSL.

## Structures

- build-logic(internal plugins, included build)
  - catalog(io.typst.spigradle.catalog): Publishes a version catalog(libs.version.toml) for each module.
  - central-publish(io.typst.spigradle.central.publish): Publishes artifacts to Maven Central.
  - docs(spigradle-docs): Generates the API docs with Dokka, and updates the versions in the Markdown documents
  - java(spigradle-java): Centralizes the Java toolchain/version.
  - publish(spigradle-publish): Publishes plugins to the Gradle Plugin Portal.
- core(spigradle-core): What Spigradle does without Gradle, for the Gradle plugin and whatever else needs it.
- gradle-plugin: The Gradle plugins paper, nukkit, bungee, ...
- scenario: Lets an AI playtest plugins, see its [AGENTS.md](scenario/AGENTS.md).
  - bridge(scenario-bridge)
  - core(scenario-core)
  - paper(scenario-paper)
  - fabric(scenario-fabric)
  - standalone(scenario-standalone)
- intellij-plugin: The IntelliJ IDEA plugin, see its [README](intellij-plugin/README.md).
- catalog
  - paper(paper-catalog)
  - nukkit(nukkit-catalog)
  - bungee(bungee-catalog)
  - common(common-catalog)

## Versioning

root [gradle.properties](gradle.properties): The Gradle plugin, catalogs, the IntelliJ plugin

Only change `spigradle.version` by hand. `updateVersions` finds out the versions of the catalogs by comparing them with the
ones on Maven Central, and writes all of them into the docs:

| Change since the published catalog                                        | Version                          |
|---------------------------------------------------------------------------|----------------------------------|
| None                                                                      | Stays, and nothing is published  |
| An alias is removed, or means another library or plugin                   | Major                            |
| An alias is added                                                         | Minor                            |
| Another version of a library                                              | Patch                            |
| Another version of Spigradle                                              | The same as the one of Spigradle |

## Release

1. Set `spigradle.version` in [gradle.properties](gradle.properties).
2. Publish what the Gradle plugin needs: `./gradlew :spigradle-core:publish`, then `./gradlew publishCentralPortal`.
3. Publish the Gradle plugin: `./gradlew :gradle-plugin:publishPlugins`. It runs `updateVersions` first.
4. Commit `gradle.properties`, `README.md` and `docs`.
5. Publish the catalogs: `./gradlew publishCatalog`, then `./gradlew publishCentralPortal`.

`publishCatalog` skips the catalogs that haven't changed. It fails without publishing anything of a catalog if its version is
wrong, if Maven Central can't be reached, or if the Gradle Plugin Portal doesn't have the Spigradle that it points to.

## Build

To build without running tests, execute the `assemble` task instead of `build`.

`./gradlew assemble`

## Manual testing

1. Run `./gradlew publishToMavenLocal` to publish Spigradle to your local repository.
2. In a Gradle project, apply Spigradle, and add `mavenLocal()` to `pluginManagement` in `settings.gradle`

```
// settings.gradle.kts
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

pluginManagement {
    repositories {
        mavenLocal()
        gradlePluginPortal()
        mavenCentral()
    }
}

rootProject.name = "my-project"
```

```
// build.gradle.kts
plugins {
    id("io.typst.spigradle.paper") version "the version published in the local repository"
}
```

3. Once you have set up the above, you can change the Spigradle code, run publishToMavenLocal, and then refresh Gradle in your test project.

## Markdown documents

Edit [README.md](README.md) and the files in [docs](docs) directly.

The versions in them are replaced in place by `./gradlew updateDocVersions`, which finds them by what is written in front of
them, e.g. `io.typst:paper-catalog:`. `./gradlew check` fails if a version is outdated, or if nothing would update it. The
versions are listed in [DocVersionTasks.kt](build-logic/docs/src/main/kotlin/io/typst/spigradle/docs/DocVersionTasks.kt).

Write a version that must not change, e.g. a minimum version, without such coordinates. Old versions belong into
[migration.md](docs/migration.md).

## Maintenance
The following must be updated consistently:
- ASM: [libs.version.toml#L6](gradle/libs.versions.toml)
- Minimum Java version: `getMinecraftMinimumJavaVersion` in [PaperPlugin.kt](gradle-plugin/src/main/kotlin/io/typst/spigradle/paper/PaperPlugin.kt)
- Kotlin version: sync with Gradle embedded Kotlin version
- Mockito: [libs.versions.toml](gradle/libs.versions.toml) and `MOCKITO` in [GradlePreviewBuild.kt](intellij-plugin/src/main/kotlin/io/typst/spigradle/intellij/preview/GradlePreviewBuild.kt)

## Good articles

- Common Gradle mistakes: https://marcelkliemannel.com/articles/2022/common-gradle-plugin-mistakes-and-good-practices
- Catalog naming conventions: https://blog.gradle.org/best-practices-naming-version-catalog-entries#catalog-entry-naming-conventions