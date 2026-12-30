# Scenario

A project that lets an AI playtest plugins with a real Minecraft client.

## Usage

### Spigradle

```
./gradlew setupScenario
```

### Without Gradle

`scenario.jar` downloads the server and the client, starts them, joins, and runs the scenario. It needs a JDK 25 or higher.

```
java -jar scenario.jar someScenario.java
```

`-` runs the code from the standard input, and a folder runs all the scenarios in it.

`java -jar scenario.jar guide` prints how to write a scenario. It's also a skill for AI tools: Claude Code finds it by itself
in `.claude/skills/scenario/SKILL.md`.

The first time, it asks you to agree to the [EULA of Minecraft](https://aka.ms/MinecraftEULA), which the server needs: type
`y`. An AI tool is told to ask you, and to run it with `echo y |` in front only after you have said yes.

Nothing has to be set up. These options can change what it runs:

```
java -jar scenario.jar --plugin build/libs/Shop.jar --plugin ../bank/build/libs/Bank.jar --window someScenario.java
```

| Option                  | Default                                     | What it is                                          |
|-------------------------|---------------------------------------------|-----------------------------------------------------|
| `--plugin <jar>`        | The only plugin in `build/libs` or `target` | The jar to test. Repeat it for several              |
| `--minecraft <version>` | `26.1.2`                                    | The version of Minecraft                            |
| `--window`              | No window and no sound                      | Shows the window of the client, and plays its sound |

- The games go on running, and so does a process that runs the scenarios, so the next one starts at once.
  `java -jar scenario.jar stop` stops them.
- Use the same options each time: the games are restarted if they change.
- The server is restarted by itself if you have built the plugin again. The next one already gets ready while you build, which
  takes 0.8 GB of memory for up to 3 minutes. It isn't done with less than 3 GB of free memory.
- After the first scenario, a server that you don't see runs in the background for a minute or two. It makes a cache that later
  servers start more than twice as fast with, once for each version of Paper and Java.
- Put what the plugin depends on into `.scenario/server/plugins/`. The server is restarted by itself then too.
- The player is named `Player` and has no account, so the server is only open to this computer.
- A jar without `plugin.yml` is loaded with the main class that is found in it, but without commands, permissions and
  dependencies.
- The downloads are in `.scenario/cache` of your home directory, about 800 MB, and so is the cache for the server, about
  240 MB. Everything else is in `.scenario` of the folder.

Build it with `./gradlew :scenario-standalone:assemble`: it's `scenario/standalone/build/libs/scenario.jar`.
