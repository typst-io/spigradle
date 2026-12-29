# scenario-core

The SDK that scenarios play Minecraft with, and the command that runs them. It calls `scenario-paper` and
`scenario-fabric`, see [scenario-bridge](../bridge/README.md) for the protocol.

## Try it by hand

`./gradlew setupScenario` of Spigradle does this, for the games in `.gradle/spigradle-debug/` of the project. Without it:

1. `./gradlew :scenario-core:assemble`, and copy `scenario/core/build/libs/scenario-core-<version>-all.jar` to
   `.gradle/scenario/sdk.jar` of the project.
2. Write the options of the JVM to `.gradle/scenario/options`, one in a line:

   ```
   -XX:TieredStopAtLevel=1
   -XX:+UseSerialGC
   ```
3. Copy `io/typst/scenario/SKILL.md` of the jar to where the AI tool looks for skills, e.g. `.claude/skills/scenario/`,
   and replace what is in `<<` and `>>`, see [the skill](#the-skill).
4. In the top folder of the project:

   ```
   java -XX:VMOptionsFile=.gradle/scenario/options -jar .gradle/scenario/sdk.jar scenarios/Shop.java
   ```

A cache makes a short scenario take 0.4 s instead of 0.6 s. Run any scenario once with
`-XX:AOTCacheOutput=.gradle/scenario/sdk.aot`, then add `-XX:AOTCache=.gradle/scenario/sdk.aot`,
`-XX:+VerifySharedSpaces` and `-Xlog:disable` to the options.

| Property           | Default                                                           | What it is                                                |
|--------------------|-------------------------------------------------------------------|-----------------------------------------------------------|
| `scenario.server`  | `.gradle/spigradle-debug/paper`                                   | The directory of the server                               |
| `scenario.clients` | `client` and the folders in `clients/` of `.gradle/spigradle-debug` | The directories of the clients, separated like a classpath |
| `scenario.plugin`  |                                                                   | The plugin whose classes `server.java` prefers            |

## The skill

`SKILL.md` has what only the installer knows in `<<` and `>>`:

| Placeholder       | What it is                                                                | Example                      |
|-------------------|---------------------------------------------------------------------------|------------------------------|
| `<<name>>`        | The name of the skill, which its folder has too                           | `scenario`                   |
| `<<folder>>`      | The folder with `.gradle/scenario`, where the commands run                | `the top folder of the project` |
| `<<command>>`     | What runs a scenario, without its file                                    | `java -jar .gradle/scenario/sdk.jar` |
| `<<player>>`      | The name of the player in the example                                     | `alice`                      |
| `<<games>>`       | A list of how the games are started                                       | ``- `./gradlew debugShop` starts the server.`` |
| `<<log>>`         | The log of the server                                                     | `.gradle/spigradle-debug/paper/logs/latest.log` |

## Rules

- The functions only throw exceptions. The verdict and the exit code belong to `Main`, so that JUnit can use the functions.
- The comments of the public functions of `Scenario`, `Client` and `Server` are what the AI reads: `generateSkill` puts them
  into `src/skill/SKILL.md`. `src/skill/names` has the names of a version of Minecraft, and a test of `scenario-fabric`
  compiles them.
- After each action of a player and before each look at a client, the SDK waits for a marker, see `Sync` in
  `scenario-fabric`. A new function of `Client` has to do it too.
- Before the player has joined, nothing can answer the marker. Only the functions of the open screen go on without it, see
  `Client.readScreen`: the player may have to answer a question of the server to join. All the others throw.
- What waits has to call `Games.requirePlayers` now and then, or a scenario waits in vain for a player who was kicked.
