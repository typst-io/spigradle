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

## Easy to get wrong
- Gson leaves out the null fields of a record, so a field of an answer of a game can be missing. The fake games of the tests have to do the same.
- The client drops a packet with an unknown payload on the network thread. See `ClientCommonPacketListenerMixin`.
