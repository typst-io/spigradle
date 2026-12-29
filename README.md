# Spigradle

[![License](https://img.shields.io/badge/License-Apache_2.0-yellowgreen.svg)](https://github.com/typst-io/spigradle/blob/master/LICENSE)
[![Gradle Plugin Portal](https://img.shields.io/gradle-plugin-portal/v/io.typst.spigradle.paper?logo=gradle)](https://plugins.gradle.org/plugin/io.typst.spigradle.paper)
![TeamCity build status](https://ci.typst.io/app/rest/builds/buildType:id:Spigradle_Build/statusIcon.svg)

![Maven Central Version](https://img.shields.io/maven-central/v/io.typst/common-catalog?label=common-catalog&logo=apachemaven)
![Maven Central Version](https://img.shields.io/maven-central/v/io.typst/paper-catalog?label=paper-catalog&logo=apachemaven)
![Maven Central Version](https://img.shields.io/maven-central/v/io.typst/bungee-catalog?label=bungee-catalog&logo=apachemaven)
![Maven Central Version](https://img.shields.io/maven-central/v/io.typst/nukkit-catalog?label=nukkit-catalog&logo=apachemaven)

An intelligent Gradle plugin for developing plugins for Paper, BungeeCord, and NukkitX.

[Migration Guide](docs/migration.md) | [Google Code Wiki](https://codewiki.google/github.com/typst-io/spigradle) | [Samples](https://github.com/spigradle/spigradle-sample)

## Features

- Auto-generate `plugin.yml`, and `paper-plugin.yml` if you need it, with main class detection
- Debug task with server download and IDEA integration
- Repository and dependency shortcuts

## Quick Start

### settings.gradle.kts (to apply [Gradle Version Catalog](https://docs.gradle.org/current/userguide/version_catalogs.html))
```kotlin
dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
    versionCatalogs {
        // apply the version catalog to use the new dependency shortcut
        create("papers") {
            from("io.typst:paper-catalog:1.0.0")
            // if you need to override the version:
            // version("spigot-api", "1.21.10-R0.1-SNAPSHOT")
            // to see the catalog declaration, double tab shift in IDE, search paper-catalog
        }
        create("commons") {
            from("io.typst:common-catalog:1.1.0")
        }
    }
}

// ...
```

### build.gradle.kts
```kotlin
plugins {
    java
    alias(papers.plugins.paper)
    alias(commons.plugins.ideaExt) // optional, allows Spigradle generates Run Configurations for debug
}

repositories {
    mavenCentral()
    paperRepos {
        papermc()
        jitpack() // for vault
    }
}

dependencies {
    compileOnly(papers.paper.api)
    compileOnly(papers.protocolLib)
    compileOnly(papers.vault.api) {
        isTransitive = false
    }
}

paper {
    depend = listOf("ProtocolLib", "Vault")
    apiVersion = "1.21"
}

paperRun { // the debug server, which the runPaper task starts
    version = "1.21.8"
    eula = true
}
```

## Table of contents

- [Plugins](#plugins)
- [Requirements](#requirements)
- [Repositories](#repositories)
- [Dependencies](#dependencies)
- [All docs](#all-docs)
- [Supporters](#supporters)

## Plugins

- **Paper**: `id 'io.typst.spigradle.paper'` - [Documentation](docs/paper_plugin.md)
- **BungeeCord**: `id 'io.typst.spigradle.bungee'` - [Documentation](docs/bungeecord_plugin.md)
- **NukkitX**: `id 'io.typst.spigradle.nukkit'` - [Documentation](docs/nukkit_plugin.md)
- **Base**: `id 'io.typst.spigradle.base'`, to share the description between them - [Documentation](docs/multimodule.md#share-the-description-between-platforms)

## Requirements

All the plugins require Gradle 9.0+, the latest version is recommended.

To update your gradle wrapper:

```
gradlew wrapper --gradle-version 9.9.4 --distribution-type all
```

## Repositories

Spigradle provides convenient shortcuts for adding Maven repositories commonly used in Minecraft plugin development. These repository shortcuts can be used in both Groovy and Kotlin DSL.

**Relations** column indicates which popular plugins/libraries are hosted in each repository.

### Repository shortcuts

Repository shortcuts are now available via platform-specific blocks: `paperRepos {}`, `bungeeRepos {}`, `nukkitRepos {}`.

#### Paper repositories (via `paperRepos {}`)

| Name          | URL                                                            | Relations                               |
|---------------|----------------------------------------------------------------|-----------------------------------------|
| spigotmc()    | https://hub.spigotmc.org/nexus/content/repositories/snapshots/ | Spigot API                              |
| papermc()     | https://repo.papermc.io/repository/maven-public/               | Paper API                               |
| purpurmc()    | https://repo.purpurmc.org/snapshots                            | Purpur API                              |
| protocolLib() | https://repo.dmulloy2.net/nexus/repository/public/             | ProtocolLib                             |
| enginehub()   | https://maven.enginehub.org/repo/                              | worldguard, worldedit, commandhelper... |
| codemc()      | https://repo.codemc.org/repository/maven-public/               | bStats                                  |
| essentialsX() | https://repo.essentialsx.net/releases/                         | EssentialsX                             |
| frostcast()   | https://ci.frostcast.net/plugin/repository/everything          | BanManager                              |

#### Bungee repositories (via `bungeeRepos {}`)

| Name                 | URL                                                      | Relations                  |
|----------------------|----------------------------------------------------------|----------------------------|
| bungeecord()         | https://central.sonatype.com/repository/maven-snapshots/ | BungeeCord API             |
| sonatype()           | https://central.sonatype.com/repository/maven-snapshots/ | (alias for bungeecord)     |
| minecraftLibraries() | https://libraries.minecraft.net                          | Brigadier                  |

#### Nukkit repositories (via `nukkitRepos {}`)

| Name                 | URL                                          | Relations |
|----------------------|----------------------------------------------|-----------|
| nukkitX()            | https://repo.opencollab.dev/maven-snapshots  | NukkitX   |
| openCollabRelease()  | https://repo.opencollab.dev/maven-releases   |           |
| openCollabSnapshot() | https://repo.opencollab.dev/maven-snapshots  |           |

#### Common repositories (via `Repositories`)

| Name       | URL                                                      | Relations |
|------------|----------------------------------------------------------|-----------|
| sonatype() | https://central.sonatype.com/repository/maven-snapshots/ |           |
| jitpack()  | https://jitpack.io                                       | Vault     |

### Groovy usage

```groovy
repositories {
    mavenCentral()
    paperRepos {
        papermc()
        protocolLib()
    }
}
```

### Kotlin usage

```kotlin
repositories {
    mavenCentral()
    paperRepos {
        papermc()
        protocolLib()
    }
}
```

## Dependencies

Spigradle provides shortcuts for common Minecraft plugin dependencies. Each shortcut automatically resolves the correct Maven coordinates and uses a sensible default version (which you can override).

**Important:** Make sure to add the corresponding repository (see [Repositories](#repositories)) before using these dependencies. The "Official repository" column indicates which repository function provides access to each dependency.

### Dependency shortcuts

Dependencies are now available via **Version Catalogs**. See [Quick Start](#quick-start) for setup.

| Catalog Alias   | Signature                                         | Default version      | Official repository       |
|-----------------|---------------------------------------------------|----------------------|---------------------------|
| spigot-api      | org.spigotmc:spigot-api:$version                 | 1.21.8-R0.1-SNAPSHOT | spigotmc()                |
| spigot-server   | org.spigotmc:spigot:$version                     | 1.21.8-R0.1-SNAPSHOT | mavenLocal(), BuildTools  |
| paper-api       | io.papermc.paper:paper-api:$version              | 1.21.8-R0.1-SNAPSHOT | papermc()                 |
| purpur-api      | org.purpurmc.purpur:purpur-api:$version          | 1.21.8-R0.1-SNAPSHOT | purpurmc()                |
| bungeecord-api  | net.md-5:bungeecord-api:$version                 | 1.21-R0.4            | sonatype()                |
| minecraftServer | org.spigotmc:minecraft-server:$version           | 1.21.8-SNAPSHOT      | mavenLocal(), BuildTools  |
| bukkit          | org.bukkit:bukkit:$version                       | 1.21.8-R0.1-SNAPSHOT | mavenLocal(), BuildTools  |
| craftbukkit     | org.bukkit:craftbukkit:$version                  | 1.21.8-R0.1-SNAPSHOT | mavenLocal(), BuildTools  |
| protocolLib     | net.dmulloy2:ProtocolLib:$version                | 5.4.0                | mavenCentral()            |
| vault-api       | com.github.MilkBowl:VaultAPI:$version            | 1.7                  | jitpack()                 |
| luckperms       | net.luckperms:api:$version                       | 5.5                  | mavenCentral()            |
| worldedit       | com.sk89q.worldedit:worldedit-bukkit:$version    | 7.3.17               | enginehub()               |
| worldguard      | com.sk89q.worldguard:worldguard-bukkit:$version  | 7.0.14               | enginehub()               |
| essentialsX     | net.essentialsx:EssentialsX:$version             | 2.21.1               | essentialsX()             |
| banManager      | me.confuser.banmanager:BanManagerBukkit:$version | 7.7.0-SNAPSHOT       | frostcast()               |
| commandHelper   | com.sk89q:commandhelper:$version                 | 3.3.4-SNAPSHOT       | enginehub()               |
| bStats          | org.bstats:bstats-bukkit:$version                | 3.0.2                | codemc()                  |
| mockBukkit      | org.mockbukkit.mockbukkit:mockbukkit-v1.21:$ver  | 4.98.0               | mavenCentral()            |
| nukkit          | cn.nukkit:nukkit:$version                        | 1.0-SNAPSHOT         | openCollabSnapshot()      |

### Groovy usage

```groovy
dependencies {
    compileOnly papers.spigot.api
}
```

### Kotlin usage

```kotlin
dependencies {
    compileOnly(papers.spigot.api)
}
```

## All docs

- [Paper Plugin](docs/paper_plugin.md)
- [Bungeecord Plugin](docs/bungeecord_plugin.md)
- [Nukkit Plugin](docs/nukkit_plugin.md)
- [Multi-Module Projects Guide](docs/multimodule.md)
- [Concepts](docs/concepts.md)

# Supporters

<a href="https://www.jetbrains.com/?from=Spigradle">
    <img src="assets/jetbrains.svg" alt="JetBrains OS License"/>
</a>
