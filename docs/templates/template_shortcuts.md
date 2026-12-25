# Repository and dependency shortcuts

Shortcuts for the repositories and dependencies commonly used in Minecraft plugin development.
To start a project with them, see the [tutorials in README](../README.md#tutorials).

## Repositories

Spigradle provides convenient shortcuts for adding Maven repositories commonly used in Minecraft plugin development. These repository shortcuts can be used in both Groovy and Kotlin DSL.

**Relations** column indicates which popular plugins/libraries are hosted in each repository.

### Repository shortcuts

Repository shortcuts are now available via platform-specific blocks: `spigotRepos {}`, `bungeeRepos {}`, `nukkitRepos {}`.

#### Spigot repositories (via `spigotRepos {}`)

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
    spigotRepos {
        papermc()
        protocolLib()
    }
}
```

### Kotlin usage

```kotlin
repositories {
    mavenCentral()
    spigotRepos {
        papermc()
        protocolLib()
    }
}
```

## Dependencies

Spigradle provides shortcuts for common Minecraft plugin dependencies. Each shortcut automatically resolves the correct Maven coordinates and uses a sensible default version (which you can override).

**Important:** Make sure to add the corresponding repository (see [Repositories](#repositories)) before using these dependencies. The "Official repository" column indicates which repository function provides access to each dependency.

### Dependency shortcuts

Dependencies are now available via **Version Catalogs**. See [the first tutorial](../README.md#1-create-a-plugin) to set up the catalogs.

| Catalog Alias   | Signature                                         | Default version      | Official repository       |
|-----------------|---------------------------------------------------|----------------------|---------------------------|
| spigot-api      | org.spigotmc:spigot-api:\$version                 | 1.21.8-R0.1-SNAPSHOT | spigotmc()                |
| spigot-server   | org.spigotmc:spigot:\$version                     | 1.21.8-R0.1-SNAPSHOT | mavenLocal(), BuildTools  |
| paper-api       | io.papermc.paper:paper-api:\$version              | 1.21.8-R0.1-SNAPSHOT | papermc()                 |
| purpur-api      | org.purpurmc.purpur:purpur-api:\$version          | 1.21.8-R0.1-SNAPSHOT | purpurmc()                |
| bungeecord-api  | net.md-5:bungeecord-api:\$version                 | 1.21-R0.4            | sonatype()                |
| minecraftServer | org.spigotmc:minecraft-server:\$version           | 1.21.8-SNAPSHOT      | mavenLocal(), BuildTools  |
| bukkit          | org.bukkit:bukkit:\$version                       | 1.21.8-R0.1-SNAPSHOT | mavenLocal(), BuildTools  |
| craftbukkit     | org.bukkit:craftbukkit:\$version                  | 1.21.8-R0.1-SNAPSHOT | mavenLocal(), BuildTools  |
| protocolLib     | net.dmulloy2:ProtocolLib:\$version                | 5.4.0                | mavenCentral()            |
| vault-api       | com.github.MilkBowl:VaultAPI:\$version            | 1.7                  | jitpack()                 |
| luckperms       | net.luckperms:api:\$version                       | 5.5                  | mavenCentral()            |
| worldedit       | com.sk89q.worldedit:worldedit-bukkit:\$version    | 7.3.17               | enginehub()               |
| worldguard      | com.sk89q.worldguard:worldguard-bukkit:\$version  | 7.0.14               | enginehub()               |
| essentialsX     | net.essentialsx:EssentialsX:\$version             | 2.21.1               | essentialsX()             |
| banManager      | me.confuser.banmanager:BanManagerBukkit:\$version | 7.7.0-SNAPSHOT       | frostcast()               |
| commandHelper   | com.sk89q:commandhelper:\$version                 | 3.3.4-SNAPSHOT       | enginehub()               |
| bStats          | org.bstats:bstats-bukkit:\$version                | 3.0.2                | codemc()                  |
| mockBukkit      | org.mockbukkit.mockbukkit:mockbukkit-v1.21:\$ver  | 4.98.0               | mavenCentral()            |
| nukkit          | cn.nukkit:nukkit:\$version                        | 1.0-SNAPSHOT         | openCollabSnapshot()      |

### Groovy usage

```groovy
dependencies {
    compileOnly spigots.spigot.api
}
```

### Kotlin usage

```kotlin
dependencies {
    compileOnly(spigots.spigot.api)
}
```

## See also

- [README.md](../README.md)
- [Spigot plugin](spigot_plugin.md)
- [Bungeecord plugin](bungeecord_plugin.md)
- [Nukkit plugin](nukkit_plugin.md)

