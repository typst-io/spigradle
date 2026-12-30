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

A cache makes each command 30 ms faster:
`java -cp .gradle/scenario/sdk.jar io.typst.scenario.LauncherCache .gradle/scenario` writes `sdk.aot`. Then add
`-XX:AOTCache=.gradle/scenario/sdk.aot`, `-XX:+VerifySharedSpaces` and `-Xlog:disable` to the options.

| Property           | Default                                                           | What it is                                                |
|--------------------|-------------------------------------------------------------------|-----------------------------------------------------------|
| `scenario.server`  | `.gradle/spigradle-debug/paper`                                   | The directory of the server                               |
| `scenario.clients` | `client` and the folders in `clients/` of `.gradle/spigradle-debug` | The directories of the clients, separated like a classpath |
| `scenario.plugin`  |                                                                   | The plugin whose classes `server.java` prefers            |

## The runner

The first scenario leaves a process, the `Runner`, which runs the next ones: Java has started there, and its compiler is fast
after some use. The command only gives it the scenario, and prints what comes back, so a short one takes 0.15 s.

- It's only left in the folders `.gradle/scenario` and `.scenario` of the current folder, if they are there, and after a
  scenario that has found a running game. It ends some seconds after the last game.
- Each folder has its own. The file `runner` tells how to reach it, only to those who can read the folder. It runs a copy of the
  jar, so that the jar can be replaced on Windows: the next command starts a new one then.
- Nothing of a scenario may be left for the next one. So a scenario that uses more than the SDK, the collections and the texts of
  Java, e.g. a thread, reflection or a file that it opens, gets a process of its own, see `Leftovers`. So does one that starts
  while another plays. The functions of `Files` that read or write a whole file are fine.
- Ending the command, e.g. with Ctrl+C, ends the scenario and the runner.

## The skill

`SKILL.md` has what only the installer knows in `<<` and `>>`:

| Placeholder       | What it is                                                                | Example                      |
|-------------------|---------------------------------------------------------------------------|------------------------------|
| `<<name>>`        | The name of the skill, which its folder has too                           | `scenario`                   |
| `<<folder>>`      | The folder with `.gradle/scenario`, where the commands run                | `the top folder of the project` |
| `<<command>>`     | What runs a scenario, without its file                                    | `java -jar .gradle/scenario/sdk.jar` |
| `<<player>>`      | The name of the player in the example                                     | `alice`                      |
| `<<games>>`       | A list of how the games are started                                       | ``- `./gradlew runPaper` starts the server.``  |
| `<<log>>`         | The log of the server                                                     | `.gradle/spigradle-debug/paper/logs/latest.log` |

## Rules

- The functions only throw exceptions. The verdict and the exit code belong to `Main`, so that JUnit can use the functions.
- The comments of the public functions of `Scenario`, `Client` and `Server` are what the AI reads: `generateSkill` puts them
  into `src/skill/SKILL.md`. `src/skill/names` has the names of a version of Minecraft, and a test of `scenario-fabric`
  compiles them.
- `Launcher` has to start fast: no lambdas, no `java.nio`, nothing else that Java has to load.
- After each action of a player and before each look at a client, the SDK waits for a marker, see `Sync` in
  `scenario-fabric`. A new function of `Client` has to do it too.
- Only `hold`, `release` and `lookAt` don't wait after them, see `Client.steer`: the main thread of the server handles them in their
  order. What looks at a game waits for them instead, also at the server or at another player, and so does what goes another way
  to the server, e.g. the chat, which has a thread of its own. `Game.call` does it for all the methods but its `BLIND_METHODS`.
- Before the player has joined, nothing can answer the marker. Only the functions of the open screen go on without it, see
  `Client.readScreen`: the player may have to answer a question of the server to join. All the others throw.
- What waits has to call `Games.requirePlayers` now and then, or a scenario waits in vain for a player who was kicked.
