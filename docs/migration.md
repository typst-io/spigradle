# Migration Tips

## 5.x <- 4.x

### The Spigot plugin is now the Paper plugin

`io.typst.spigradle.spigot` is gone, use `io.typst.spigradle.paper`. It still generates `plugin.yml`, so the JAR also works on
the same servers as before. Only the names in the build scripts change:

| Old (4.x)                         | New (5.x)                        |
|-----------------------------------|----------------------------------|
| `io.typst.spigradle.spigot`       | `io.typst.spigradle.paper`       |
| `io.typst.spigradle.spigot-base`  | `io.typst.spigradle.paper-base`  |
| `spigot { }`                      | `paper { }`                      |
| `debugSpigot { }`                 | `paperRun { }`                   |
| `spigotRepos { }`                 | `paperRepos { }`                 |
| `compileOnlySpigot`               | `paperLibrary`                   |
| `spigotLibrariesClasspath`        | `paperLibrariesClasspath`        |
| `detectSpigotEntrypoints`         | `detectPaperEntrypoints`         |
| `generateSpigotPluginDescription` | `generatePaperPluginDescriptor`  |
| `debugProjectName`                | `runPaper`                       |
| `prepareProjectName`              | `preparePaper`                   |
| `cleanDebugProjectName`           | `cleanPaper`                     |

```diff
plugins {
-   id("io.typst.spigradle.spigot") version "4.1.3"
+   id("io.typst.spigradle.paper") version "5.0.0"
}

repositories {
-   spigotRepos { papermc() }
+   paperRepos { papermc() }
}

-spigot {
+paper {
    apiVersion = "1.21"
}

-debugSpigot {
+paperRun {
    version = "1.21.8"
}
```

The debug server stays in `.gradle/spigradle-debug/paper/`. The generated `plugin.yml` is now in
`build/generated/spigradle/paper/resources` instead of `build/generated/spigradle/spigot/resources`.

The task that starts the debug server has the same name in every project now. If several projects of a build are plugins,
`./gradlew runPaper` starts the server of the one that has the plugins of all the others. Use the path to start a certain one,
e.g. `./gradlew :shop:runPaper`.

### The tasks for `bungee.yml` and `plugin.yml` are named after the descriptor

`description` is also an option in these files, so the tasks that generate them have a new name:

| Old (4.x)                         | New (5.x)                        |
|-----------------------------------|----------------------------------|
| `generateBungeePluginDescription` | `generateBungeePluginDescriptor` |
| `generateNukkitPluginDescription` | `generateNukkitPluginDescriptor` |

The constant `GENERATE_PLUGIN_DESCRIPTION_TASK_NAME` of the plugin classes is now `GENERATE_PLUGIN_DESCRIPTOR_TASK_NAME`.

### Plugins of the same build are on the debug server

If `compileOnly` has a project that applies `io.typst.spigradle.paper`, its plugin is put into the debug server too. Before,
it was searched on SpigotMC if it was in `depend`. Use the new `runPaperOnly` for a plugin that the code doesn't use, see
[Debug several plugins in one server](paper_plugin.md#debug-several-plugins-in-one-server).

### The catalog of Spigot is now the one of Paper

`io.typst:spigot-catalog` won't get new versions, use `io.typst:paper-catalog`:

```diff
versionCatalogs {
-   create("spigots") {
-       from("io.typst:spigot-catalog:1.1.1")
+   create("papers") {
+       from("io.typst:paper-catalog:1.0.0")
    }
}
```

Only the aliases of the plugins are new, the libraries have the same ones, e.g. `papers.spigot.api` and `papers.paper.api`:

| Old (4.x)                             | New (5.x)                           |
|---------------------------------------|-------------------------------------|
| `spigots.plugins.spigot`              | `papers.plugins.paper`              |
| `spigots.plugins.spigotBase`          | `papers.plugins.paperBase`          |
| `spigots.gradle.spigot.plugin`        | `papers.gradle.paper.plugin`        |
| `spigots.gradle.spigotBase.plugin`    | `papers.gradle.paperBase.plugin`    |

### The debug port is only open to the same machine

The debug server listened for debuggers on all addresses (`*:5005`). It's now `127.0.0.1:5005`, because whoever connects to the
port can run any code without a password.

Nothing changes if the debugger runs on the same machine, e.g. with the `Debug$ProjectName` configuration of IDEA. If you
debug a server in a container or on another machine, the debugger can't connect anymore. Open the port again, but only in a
network you trust:

```kotlin
paperRun {
    // replaces the default argument
    jvmArgs = listOf("-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=*:5005")
}
```

### Packages

Only builds that import these classes have to change:

| Old (4.x)                                                                                  | New (5.x)                                     |
|--------------------------------------------------------------------------------------------|-----------------------------------------------|
| `io.typst.spigradle.spigot.SpigotExtension`, `SpigotPlugin`, `SpigotBasePlugin`            | `io.typst.spigradle.paper.PaperExtension`, `PaperPlugin`, `PaperBasePlugin` |
| `io.typst.spigradle.spigot.Command`, `Permission`                                          | `io.typst.spigradle.Command`, `Permission`    |
| The other classes in `io.typst.spigradle.spigot`                                           | The same names in `io.typst.spigradle.paper`  |

### New Feature: `spigradle { }`

`paper`, `bungee` and `nukkit` take their defaults from it, so the platforms and modules of a build can
[share the description](multimodule.md#share-the-description-between-platforms).

### New Feature: `paper-plugin.yml`

It's generated in addition to `plugin.yml` if you set an option that only it has, e.g. `bootstrapper`. Read
[what that changes](paper_plugin.md#paper-pluginyml) first: Paper then ignores `commands` and `libraries`.

## 4.x <- 3.x

### Plugin ID Change

The Spigot plugin ID has been renamed for consistency:

```diff
plugins {
-   id("io.typst.spigradle") version "3.7.3"
+   id("io.typst.spigradle.spigot") version "4.1.3"
}
```

### Task Name Changes

All platform tasks have been renamed for clarity:

| Old (3.x)                   | New (4.x)                         |
|-----------------------------|-----------------------------------|
| `detectSpigotMain`          | `detectSpigotEntrypoints`         |
| `detectBungeeMain`          | `detectBungeeEntrypoints`         |
| `detectNukkitMain`          | `detectNukkitEntrypoints`         |
| `generateSpigotDescription` | `generateSpigotPluginDescription` |
| `generateBungeeDescription` | `generateBungeePluginDescription` |
| `generateNukkitDescription` | `generateNukkitPluginDescription` |

### Extension Property Changes

Property names changed from plural to singular:

```diff
spigot {
-   depends = listOf("Vault", "ProtocolLib")
-   softDepends = listOf("WorldEdit")
+   depend = listOf("Vault", "ProtocolLib")
+   softDepend = listOf("WorldEdit")
}

debugSpigot {
-   downloadSoftDepends = true
+   downloadSoftDepend = true
}
```

### Load Property

The `Load` enum has been removed. Use string literals instead:

```diff
-import io.typst.spigradle.spigot.Load

spigot {
-   load = Load.STARTUP      // or Load.POST_WORLD
+   load = "STARTUP"         // or "POSTWORLD"
}
```

### New Base Plugins

New base plugins provide extension and repository DSL without YAML generation:

- `io.typst.spigradle.spigot-base`
- `io.typst.spigradle.bungee-base`
- `io.typst.spigradle.nukkit-base`

Use base plugins when you only need dependency shortcuts without automatic `plugin.yml` generation.

### New Feature: Version Catalogs

Version Catalogs are now available for managing Spigradle plugins and dependencies:

**settings.gradle.kts**
```kotlin
dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
    versionCatalogs {
        create("spigots") {
            from("io.typst:spigot-catalog:1.1.1")
        }
        create("commons") {
            from("io.typst:common-catalog:1.1.0")
        }
    }
}
```

**build.gradle.kts**
```kotlin
plugins {
    java
    alias(spigots.plugins.spigot)
    alias(commons.plugins.ideaExt) // optional, for debug Run Configurations
}

repositories {
    mavenCentral()
    spigotRepos {
        papermc()
        jitpack()
    }
}

dependencies {
    compileOnly(spigots.paper.api)
    compileOnly(spigots.protocolLib)
    compileOnly(spigots.vault.api)
}
```

Available catalogs:
- `io.typst:spigot-catalog` - Spigot/Paper dependencies and plugins
- `io.typst:bungee-catalog` - BungeeCord dependencies and plugins
- `io.typst:nukkit-catalog` - NukkitX dependencies and plugins
- `io.typst:common-catalog` - Common dependencies (Lombok, idea-ext, etc.)

## 3.x <- 2.x

- The groupId has been changed from `kr.entree.spigradle` to `io.typst.spigradle`.
- No more implicit repo/dep: need to declare repository(spigotmc)
- No more @Plugin annotation: the main class will be detected automatically.
- The Gradle version must be 8.x or higher (ex: 8.14.3)
  - If you use gradle wrapper, edit the `distributionUrl` in `gradle/wrapper/gradle-wrapper.properties` ex)
    `gradle-8.14.3-all.zip`
- The Gradle JVM version must be 17 or higher.
- The options `main`, `name`, `version`, `description` are changed type Property<String> from String
  - Configuration example: `spigot { description.set("my description") }`

![img.png](./../assets/idea-gradle-jvm.png)

## 2.x <- 1.x

- The task `spigotPluginYaml` renamed to `generateSpigotDescription`
- The annotation `@Plugin` repackaged to `@io.typst.spigradle.annotations.Plugin`.
