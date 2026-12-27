# mcp-bridge

What the MCP server and the games talk with. None of them needs Spigradle; it only puts them together, see below.

```
AI tool --stdio--> mcp-server --HTTP--> paper-mcp  (a server plugin)
                                   \--> fabric-mcp (a client mod)
```

## Files

```
java -jar mcp-server.jar --server <directory> --client <directory> [--instructions <file>]
```

The directories are the ones that the games run in. The MCP server reads two files in each:

| Path                 | Content                                                    |
|----------------------|------------------------------------------------------------|
| `minecraft-mcp.json` | `{"url", "token", "pid"}`, written by the plugin or the mod while the game runs |
| `logs/latest.log`    | The log of the game, also after it has stopped             |

- The plugin and the mod work as soon as they are installed. Who can read `minecraft-mcp.json` can run any code on the
  server, so never install the plugin on a public server.
- `paper-mcp` cancels the kicks of the server for spamming and flying, for players on the same machine. Plugins still see
  the `PlayerKickEvent`, as cancelled. The packet limiter of Paper has no event, so it still applies.
- `--instructions` adds a text for the AI, for what only the project knows: how to build it and start the games.
- `fabric-mcp` hides the window of the client if the system property `minecraft.mcp.hidden` is `true`.
- A killed game leaves its file. The file is valid only if the process `pid` runs and started before the file was
  written.

## Calls

`POST <url>/rpc` with `Authorization: Bearer <token>` and `{"method": "...", "params": {...}}`. The answer is
`{"result": ...}` or `{"error": "<message for the AI>"}`, both with the status 200.

`since` and `cursor`: entries have a growing `seq`. Reading with `since` returns the entries after it, and the `cursor`
to continue from. A cursor stays valid after the game is restarted. `omitted` is how many older matches the `limit` left
out, and `dropped` is there if entries after `since`, matching or not, are already forgotten. See `Journal`.

`?` marks optional parameters, `=` their defaults.

### Server

| Method          | Parameters                    | Result                                                                                                                              |
|-----------------|-------------------------------|-------------------------------------------------------------------------------------------------------------------------------------|
| `status`        |                               | `ready` (it has finished starting), `version`, `minecraftVersion`, `port`, `onlineMode`, `players: [{name, world, x, y, z}]`, `plugins: [{name, version, enabled}]`, `eventCursor` |
| `command.run`   | `command`, `collectMs?`       | `success`, `output: [line]`: what is logged for `collectMs` after the command, without color codes. By default until nothing comes for 0.1 s, or 0.3 s if there is nothing |
| `java.execute`  | `code`, `timeoutMs?=10000`, `clientDirectory?`, `id?` | `value`, after the server has finished starting |
| `java.cancel`   | `id`                          | `{}`, also if no `java.execute` with this `id` runs                                                                                 |
| `events.watch`  | `type`                        | `type` (the full class name), `cursor`, `listeners: [{plugin, priority, ignoreCancelled, listener}]`                                |
| `events.unwatch`| `type?` (all)                 | `watching: [type]`                                                                                                                  |
| `events.read`   | `since?=0`, `type?`, `limit?=50` | `cursor`, `events: [{seq, time, type, cancelled?, cancelledAt?, mainThread, values: {getter: value}}]`                           |

`values` has the getters and the other accessors, e.g. `message` and `blockList`. `cancelledAt` is the priority of the
listener that cancelled the event; it's also `LOWEST` if the event was fired already cancelled.

`code` is the body of a Java method that returns an `Object`, run on the main thread. A single expression is returned
without `return`, a missing `return` and a missing last semicolon are accepted, and `import` lines can come first. The
packages of `org.bukkit` that the server has and `java.util` are imported, except `org.bukkit.material` and
`org.bukkit.craftbukkit`, and the classes of all the plugins are available.

`wait(ticks);` in the code pauses it without blocking the main thread, also in loops and in `if`: what follows is compiled
as a callback, see `WaitRewriter`. It doesn't work in a lambda, a class or `synchronized`. A code that takes too long is
stopped at a `wait`, and only what is in its `finally` still runs.

`java.cancel` stops the `java.execute` with the same `id` in the same way, and its answer is the error `Cancelled`. The
caller chooses the `id`, a new one for each call. A code that hasn't started yet never runs, also if the cancel comes
before its `java.execute`. What runs between two `wait`s can't be stopped. The plugin doesn't notice that a caller has
closed its connection, so the MCP server calls `java.cancel` when the AI tool cancels `execute_java`.

`client` in the code plays as the player: the plugin calls the mod like the MCP server does, with the
`minecraft-mcp.json` in `clientDirectory`. It reads the file at each call, so the client can start while the code waits.
See `SnippetClient` for the methods. They block the main thread of the server until the client has done it, and the
server reacts to it at the next `wait`.

`command.run` fires a `ServerCommandEvent` first, like the console. `success` is false if a plugin cancels it.

`type` of `events.watch` is the full name of an event, or its simple name if no other event has it.

Items are like the ones of the client, with `meta` for what else their `ItemMeta` has, as `ItemMeta.serialize()` gives it.

### Client

| Method         | Parameters                                                                                       | Result                                                                                     |
|----------------|--------------------------------------------------------------------------------------------------|--------------------------------------------------------------------------------------------|
| `status`       |                                                                                                  | `ready` (it has finished loading and shows its first screen), `minecraftVersion`, `username`, `inWorld`, `server` (address or null), `screen: {type, title}` or null, `chatCursor` |
| `server.join`  | `address`                                                                                        | `{}` when it starts to connect; an error unless the title, multiplayer or disconnected screen is open |
| `screenshot`   | `hud?=true`, `maxSize?=1280`                                                                      | `mimeType`, `data` (base64), `width`, `height`                                              |
| `gui.read`     |                                                                                                  | `open`, `type`, `title`, `cursor: item?`, `slots?: [{slot, inventory, ...item}]`, `widgets: [{index, type, text, active, value?}]`, `lines?` (of a sign) |
| `gui.action`   | `action`, `slot?`, `hotbar?`, `widget?` (index or text), `text?`, `waits?=true`                    | the same as `gui.read`, as soon as the server has answered, or after 5 ticks                 |
| `chat.send`    | `message` (a command if it starts with `/`)                                                      | `cursor` from before it was sent                                                            |
| `chat.read`    | `since?=0`, `contains?`, `limit?=50`                                                             | `cursor`, `messages: [{seq, time, kind, text, formatted}]`                                  |
| `input`        | `keys?`, `mode?=press`, `durationMs?=50`, `yaw?`, `pitch?`, `lookAt?: {x, y, z}`, `hotbar?`, `waits?=true` | `x`, `y`, `z`, `yaw`, `pitch`, `target`                                                     |
| `player.state` |                                                                                                  | `x`, `y`, `z`, `yaw`, `pitch`, `dimension`, `gameMode`, `health`, `food`, `hotbar`, `target`, `inventory: [{slot, ...item}]`, `hud: {actionBar, title, subtitle, bossBars, sidebar: {title, lines}, tabHeader, tabFooter}` |

- The `type` of a screen is the simple name of its class in the game, e.g. `TitleScreen`, `JoinMultiplayerScreen`,
  `ConnectScreen`, `DisconnectedScreen`, `ContainerScreen` (a chest or a menu of a plugin), `SignEditScreen` and
  `DeathScreen`. The `type` of a widget is `button`, `checkbox`, `slider`, `text_field` or `text`.
- An item is `id`, `count`, and `name` and `lore: [line]` if it has them. Empty slots are left out.
- `inventory` of a slot is whether it belongs to the inventory of the player, not to the menu.
- `slot` is the index in the open menu for `gui.*`, and in the inventory of the player for `player.state`: 0-8 are the
  hotbar, 36-39 the boots to the helmet and 40 the off hand.
- `formatted`, `name`, `lore` and the texts of `hud` have the colors as `§` codes, `§#rrggbb` for the other colors;
  `text` and `title` of a screen don't. `name` is only there if it isn't the normal name of the item.
- `kind` is `chat`, `system` or `action_bar`.
- `action` is `click`, `right_click`, `shift_click`, `drop`, `swap` (with `hotbar` 0-8, or 40 for the off hand),
  `click_widget`, `type` (replaces the text of `widget`, by default the first text field, or the lines of a sign) or
  `close` (sends the text of a sign, and respawns on the death screen).
- Without `waits`, `gui.action` and `input` return `{}` right after the action.
- `keys` are `forward`, `back`, `left`, `right`, `jump`, `sneak`, `sprint`, `attack`, `use`, `pick`, `drop`, `swap_hands`
  and `inventory`. `mode` is `press` (for `durationMs`), `hold` or `release` (all of them without `keys`). `attack` is a
  single click unless `durationMs` is more than 50, which digs.
- `target` is what the crosshair is at: `{block, x, y, z, face}` or `{entity, name, x, y, z}`, or null.

## With Spigradle

Spigradle contains the three jars. `setupMcp` registers the MCP server in the file of the AI tool, e.g. `.mcp.json`, and
installs the plugin, and `runClient` puts the mod into the client and hides its window with `--hidden`. Everything is in
`.gradle/spigradle-debug/` of the project:

| Path                           | Written by  | Content                                                              |
|--------------------------------|-------------|----------------------------------------------------------------------|
| `mcp/mcp-server-<version>.jar` | `setupMcp`  | The MCP server. The version is `mcp.version` of `gradle.properties`   |
| `mcp/instructions.md`          | `setupMcp`  | `--instructions`: the tasks that start the games                     |
| `mcp/fabric-mcp.jar`           | `runClient` | The mod                                                              |
| `paper/plugins/paper-mcp.jar`  | `setupMcp`  | The plugin                                                           |
| `paper/`                       |             | `--server`                                                           |
| `client/`                      |             | `--client`                                                           |
