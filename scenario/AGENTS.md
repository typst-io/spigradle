# AGENTS.md

Scenario: lets an AI playtest Minecraft plugins on a real server and a real client.

- `bridge`: the HTTP server that is bundled in the plugin and the mod, see its [README](bridge/README.md) for the protocol
- `core`: the SDK that a scenario plays with, the command that runs it (`sdk.jar`), and the skill, generated from the comments of its public functions
- `paper`: the plugin for the server
- `fabric`: the mod for the client
- `standalone`: `scenario.jar`, which downloads and starts the games by itself, for who doesn't use Gradle. The others must not depend on it

## Commands
- Test: `./gradlew :scenario-bridge:test :scenario-core:test :scenario-paper:test :scenario-fabric:test :scenario-standalone:test`
- Measure how much of the code of the client the SDK can access: `./gradlew :scenario-fabric:clientCoverage`

## Rules
- `gradle-plugin` bundles the jars of `core`, `paper` and `fabric`, fills in the `<<placeholders>>` of the skill, and `spigradle-core` reads `scenario.json`. Run `./gradlew :spigradle-core:test :gradle-plugin:test` after changing any of them, their names, their variants or the protocol.
- There is no MCP server on purpose: an AI tool with a shell gains nothing from it.

- The games keep their 20 ticks a second. To be faster, don't wait for a tick that has nothing to do, see "Waiting" in
  [bridge/README.md](bridge/README.md#waiting).

## Easy to get wrong
- `scenario.jar` starts the server without the launcher of Paper, see `ServerBoot`, `ServerCache` and `ServerTraining`. The
  start has to stay the same for a plugin: compare the registries, the tags and the log with a server that was started with
  `-jar` after changing it. A server without a cache starts with `-jar`, so test both.
- The JVM (Java 25) writes no cache if the code has more than 24,576 types of methods: Paper is close to it, so the training runs
  as little code as it can, and tries it without the lambdas if it has failed.
- What is new in `TickWork` has to count as work if it can't be found out: a function that returns too early makes a right plugin
  fail.
- `Javac` keeps its compiler, which goes on writing into the first output that it got. Look at the classes, not only at whether it
  says that it has compiled them.
- Gson leaves out the null fields of a record, so a field of an answer of a game can be missing. The fake games of the tests have to do the same.
- The client drops a packet with an unknown payload on the network thread. See `ClientCommonPacketListenerMixin`.
