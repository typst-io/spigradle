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

Nothing has to be set up. `scenario.properties` in the folder that you run the command in can change this:

| Property  | Default                                    | What it is                                                  |
|-----------|--------------------------------------------|-------------------------------------------------------------|
| `plugin`  | The only plugin in `build/libs` or `target` | The jar to test, several with a comma                       |
| `version` | `26.1.2`                                   | The version of Minecraft                                    |
| `hidden`  | `true`                                     | Whether the client has no window and no sound               |

- The games go on running, so the next scenario starts at once. `java -jar scenario.jar stop` stops them.
- The server is restarted by itself if you have built the plugin again.
- Put what the plugin depends on into `.scenario/server/plugins/`. The server is restarted by itself then too.
- The player is named `Player` and has no account, so the server is only open to this computer.
- A jar without `plugin.yml` is loaded with the main class that is found in it, but without commands, permissions and
  dependencies.
- The downloads are in `.scenario/cache` of your home directory, about 800 MB, and everything else in `.scenario` of the
  folder.

Build it with `./gradlew :scenario-standalone:assemble`: it's `scenario/standalone/build/libs/scenario.jar`.
