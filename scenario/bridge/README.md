# scenario-bridge

What the SDK and the games talk with. None of them needs Spigradle; it only puts them together, see below.

```
scenario (.java) --> scenario-core --HTTP--> scenario-paper  (a server plugin)
                                       \--> scenario-fabric (a client mod)
```

## Files

The SDK knows the directories that the games run in, see [scenario-core](../core/README.md). It reads two files in
each:

| Path              | Content                                                    |
|-------------------|------------------------------------------------------------|
| `scenario.json`   | `{"url", "token", "pid"}`, written by the plugin or the mod while the game runs |
| `logs/latest.log` | The log of the game, also after it has stopped             |

- The plugin and the mod work as soon as they are installed. Who can read `scenario.json` can run any code on the
  server, so never install the plugin on a public server.
- `scenario-paper` cancels the kicks of the server for spamming and flying, for players on the same machine. Plugins still see
  the `PlayerKickEvent`, as cancelled. The packet limiter of Paper has no event, so it still applies.
- `scenario-fabric` hides the window of the client if the system property `scenario.hidden` is `true`.
- A killed game leaves its file. The file is valid only if the process `pid` runs and started before the file was
  written.

## Calls

`POST <url>/rpc` with `Authorization: Bearer <token>` and `{"method": "...", "params": {...}}`. The answer is
`{"result": ...}` or `{"error": "<message for whoever wrote the code>"}`, both with the status 200.

`since` and `cursor`: entries have a growing `seq`. Reading with `since` returns the entries after it, and the `cursor`
to continue from. A cursor stays valid after the game is restarted. `omitted` is how many older matches the `limit` left
out, and `dropped` is there if entries after `since`, matching or not, are already forgotten. The titles and the action
bars are remembered apart from the chat, so that they don't push it out: `droppedLanes` has their kinds if some of them are
forgotten. See `Journal`.

`?` marks optional parameters, `=` their defaults.

### Server

| Method          | Parameters                    | Result                                                                                                                              |
|-----------------|-------------------------------|-------------------------------------------------------------------------------------------------------------------------------------|
| `status`        |                               | `ready` (it has finished starting), `version`, `minecraftVersion`, `port`, `onlineMode`, `players: [{name, world, x, y, z}]`, `plugins: [{name, version, enabled}]` |
| `command.run`   | `command`                     | `success`, `output: [line]`: what is logged after the command, without color codes. It answers at once unless more may come, see [Waiting](#waiting) |
| `java.execute`  | `code`, `timeoutMs?=10000`, `id?`, `plugin?` | `value`, after the server has finished starting |
| `java.cancel`   | `id`                          | `{}`, also if no `java.execute` with this `id` runs                                                                                 |
| `ticks.wait`    | `ticks`                       | `{}` after so many ticks                                                                                                            |
| `events.watch`  | `type`                        | `type` (the full class name), `cursor`: the events of the type are recorded from now on, the latest 1000 of each type             |
| `events.read`   | `type` (full name), `since?=0`, `limit?=50` | `cursor`, `events: [{seq, time, type, cancelled?, cancelledAt?, cancelledBy?, mainThread, values: {getter: value}}]`     |
| `events.unwatch`| `type?` (all)                 | `{}`                                                                                                                                |

`code` is the body of a Java method that returns an `Object`, run on the main thread. A single expression is returned
without `return`, a missing `return` and a missing last semicolon are accepted, and `import` lines can come first. The
packages of `org.bukkit` that the server has and `java.util` are imported, except `org.bukkit.material` and
`org.bukkit.craftbukkit`, and the classes of all the plugins are available.

`plugin` is the name of the plugin whose classes come first: another one can have an other version of a library.

A returned text of more than 10,000 characters, or a value with more than 1,000 elements, is an error, in the client too: a
check could pass although what is left out is wrong. The values of events and packets are shortened instead.

`wait(ticks);` in the code pauses it without blocking the main thread, also in loops and in `if`: what follows is compiled
as a callback, see `WaitRewriter`. It doesn't work in a lambda, a class or `synchronized`. A code that takes too long is
stopped at a `wait`, and only what is in its `finally` still runs.

`java.cancel` stops the `java.execute` with the same `id` in the same way, and its answer is the error `Cancelled`. The
caller chooses the `id`, a new one for each call. A code that hasn't started yet never runs, also if the cancel comes
before its `java.execute`. What runs between two `wait`s can't be stopped. The plugin doesn't notice that a caller has
closed its connection, so the SDK calls `java.cancel` when a scenario ends too early.

`type` of `events.watch` is the full name of an event, or its simple name if no other event has it. `values` has the getters
and the other accessors, e.g. `message` and `blockList`. `cancelledAt` is the priority of the listener that cancelled the
event; it's also `LOWEST` if the event was fired already cancelled. `cancelledBy` are the plugins that could have done it:
their listeners ran between the last time that it wasn't cancelled and the first time that it was.

`command.run` fires a `ServerCommandEvent` first, like the console. `success` is false if a plugin cancels it.

Items are like the ones of the client, with `meta` for what else their `ItemMeta` has, as `ItemMeta.serialize()` gives it.

### Client

| Method         | Parameters                                                                                       | Result                                                                                     |
|----------------|--------------------------------------------------------------------------------------------------|--------------------------------------------------------------------------------------------|
| `status`       |                                                                                                  | `ready` (it has finished loading and shows its first screen), `minecraftVersion`, `username`, `inWorld`, `server` (address or null), `disconnected` (why, while the screen shows it, or null), `screen: {type, title}` or null, `question: [button]` (the buttons of the open screen if the server waits until one is clicked, or null), `chatCursor` |
| `server.join`  | `address`                                                                                        | `{}` when it starts to connect; an error unless the title, multiplayer or disconnected screen is open |
| `screenshot`   | `hud?=true`, `maxSize?=1280`                                                                      | `mimeType`, `data` (base64), `width`, `height`                                              |
| `screen.read`  |                                                                                                  | `open`, `type`, `title`, `carried: item?` (by the mouse), `slots?: [{slot, inventory, ...item}]`, `widgets: [{type, text, active, value?}]` |
| `screen.input` | `text`                                                                                           | `{}`: it replaces the text of the open sign, of the text field with the focus, or of the first one if none has it |
| `mouse.hover`  | `slot` or `text`, `since?=0`                                                                     | `{}` when the mouse is there. `slot` is `-999` for next to the menu. `text` is of a button or a text field, or of a message after `since` if no menu is open: it opens the chat |
| `keys`         | `keys: [name]`, `mode`                                                                           | `{}`: on the open screen if there is one, otherwise in the world                             |
| `look`         | `x`, `y`, `z`                                                                                    | `{}`                                                                                       |
| `reset`        |                                                                                                  | `respawned`: it closes what is open, except for a `question` of the server, lets go of the keys and takes the mouse away. A dead player respawns, and is alive after a `sync` |
| `chat.send`    | `message` (a command if it starts with `/`), an error if the player is dead or has a `question` open                                                      | `cursor` from before it was sent                                                            |
| `chat.complete`| `text`                                                                                           | `suggestions: [text]`: what the tab key suggests after it                                  |
| `sync`         | `plugin?=true`                                                                                   | `{}` when the server has handled what the player did, and the client has got what came of it, see [Waiting](#waiting). `plugin` is whether the server has `scenario-paper` |
| `chat.read`    | `since?=0`, `limit?=50`                                                                          | `cursor`, `messages: [{seq, time, kind, text}]`                                  |
| `player.state` |                                                                                                  | `x`, `y`, `z`, `yaw`, `pitch`, `dimension`, `gameMode`, `health`, `food`, `selectedSlot`, `inventory: [{slot, inventory, ...item}]`, `target`, `sidebar: {title, lines}`, `bossBars: [{name, progress}]`, `tabHeader`, `tabFooter` |
| `java.execute` | `code`                                                                                           | `value`, only while the player is in a world                                               |
| `packets.watch` | `type`                                                                                          | `cursor`: the packets of the type, e.g. `ClientboundLevelParticlesPacket`, are recorded from now on, the latest 1000 of each type |
| `packets.read` | `type`, `since?=0`, `limit?=50`                                                                   | `cursor`, `packets: [{seq, time, type, values: {getter: value}}]`                          |
| `packets.unwatch` | `type?` (all)                                                                                 | `{}`                                                                                       |
| `ticks.wait`   | `ticks`                                                                                          | `{}` after so many ticks of the client                                                     |

- Every method has the parameters `syncBefore?=false`, `syncAfter?=false` and `plugin?=true` too: it does a `sync` before or after
  it, in the same request. What needs the main thread is done there in the turn in which the answer of the server is handled, so
  it doesn't have to wait for a frame once more. If the method has made the player leave, the `sync` after it isn't an error.
- `java.execute` of the client is like the one of the server, with the packages of `net.minecraft` imported, but without
  `wait`. The names in the game change with its version.
- The `type` of a screen is the simple name of its class in the game, e.g. `TitleScreen`, `JoinMultiplayerScreen`,
  `ConnectScreen`, `DisconnectedScreen`, `ContainerScreen` (a chest or a menu of a plugin), `SignEditScreen` and
  `DeathScreen`. The `type` of a widget is `button`, `checkbox`, `slider`, `text_field` or `text`.
- An item is `id`, `count`, and `name` and `lore: [line]` if it has them. Empty slots are left out.
- `inventory` of a slot is whether it belongs to the inventory of the player, not to the menu.
- `slot` is the index in the open menu for `screen.read` and `mouse.hover`, and in the inventory of the player for `player.state`: 0-8 are the
  hotbar, 36-39 the boots to the helmet and 40 the off hand.
- No text of the client has colors. `name` is only there if it isn't the normal name of the item.
- `kind` is `chat`, `system`, `action_bar`, `title` or `subtitle`.
- `keys` are `left_click`, `right_click`, `shift`, `ctrl`, `forward`, `back`, `left`, `right`, `jump`, `sneak`, `sprint`,
  `attack`, `use`, `pick`, `drop`, `swap_hands`, `inventory`, `hotbar.1` to `hotbar.9` and `escape`. `left_click` is the same
  as `attack`, `right_click` as `use`, `shift` as `sneak` and `ctrl` as `sprint`. `mode` is `press` (once), `hold` or
  `release` (all of them without `keys`).
- The mouse is only where the game believes that it is: the one of the user doesn't move. A button needs a `mouse.hover`
  before, and a `mouse.hover` while a button is held drags. Links, files and the clipboard in the chat aren't clicked.
- Before the player is in a world, `screenshot`, `screen.read`, `screen.input`, `mouse.hover` and `keys` work on the open
  screen, e.g. on the question for a resource pack (`PackConfirmScreen`). `sync`, `look`, `chat.send`, `chat.complete`,
  `player.state` and `java.execute` are errors.
- A `question` is the one for a resource pack (`PackConfirmScreen`), also in a world, or the code of conduct of the server
  (`CodeOfConductScreen`). A dialog isn't one: it may only tell something.
- `escape` closes the open screen, if there is one: it sends the text of a sign, and respawns on the death screen.
- `target` is what the crosshair is at: `{block, x, y, z, face}` or `{entity, name, x, y, z}`, or null.

## Waiting

The games run 20 ticks a second, as always. But most of what a player or a command does is done between two ticks, so nothing
waits for a tick that has nothing to do for it. What can't be found out counts as something to do, e.g. in another version of
the server.

- `sync` is answered at once, or at the end of the tick if the next tick runs something of a plugin or a data pack (a task that
  is due, a timer, a listener of an event of the ticks), changes the world (a block was changed), or tells the player
  something that can't be told before, or if another thread has worked since the last tick. See `TickWork` and `OtherThreads`
  in `scenario-paper`.
- `command.run` waits for the next tick for the same reasons. If a task is left then, or another thread has worked, it goes on
  until nothing is logged for 0.1 s, or for 0.3 s if there is no output. It doesn't notice a thread that only looks for work now
  and then.
- `keys` clicks in the world at once, but the same key only once in a tick, and it hits an entity only 5 ticks after the last click: a
  hit is weaker the sooner it comes. What takes time, such as walking, sneaking, digging and eating, takes the ticks that it needs.
- `keys` with `hold` or `release` and `look` don't wait for the tick in which the client tells the server, so several of them in a row
  happen in the same one. What needs them to be told waits for it: `sync`, and a click, which does something else while the player
  sneaks. Only the same key waits for a tick before it changes again: the game looks at the keys in its ticks, so it would never
  see one that goes down and up between two of them.
- Paper ignores a right click if more than 9 of their packets come in 0.3 seconds, and one has up to 4 of them. So `keys` waits
  before a right click that would be ignored.
- Each call waits for the end of the frame that is being drawn, so whatever can be done at once is done in one call on the main
  thread, see `GameThread.callUntilDone`. A client whose window is shown runs without the limit on the compiler of the JVM: with it,
  many entities make a frame take 40 ms.
- A hidden client draws 20 frames a second, and fewer while calls keep coming. A `screenshot` draws its own.
- Paper disconnects a player who sends more than 500 packets a second for 7 seconds, so `sync` waits if there are too many.

## With Spigradle

Spigradle contains the three jars. `setupScenario` installs the SDK with its skill and the plugin, and `runClient` puts the mod
into the client and hides its window with `--hidden`. Everything except the skill is in `.gradle/` of the project:

| Path                                              | Written by      | Content                                 |
|---------------------------------------------------|-----------------|-----------------------------------------|
| `scenario/sdk.jar`                                | `setupScenario` | `scenario-core` with what it needs      |
| `scenario/options`, `scenario/sdk.aot`            | `setupScenario` | The options of the JVM, and its cache   |
| `scenario/runner*`                                | A scenario      | The process that runs the next ones, see [scenario-core](../core/README.md#the-runner) |
| `spigradle-debug/paper/plugins/scenario-paper.jar` | `setupScenario` | `scenario-paper`                        |
| `spigradle-debug/mods/scenario-fabric.jar`        | `runClient`     | `scenario-fabric`                       |
| `spigradle-debug/paper/`                          |                 | Where the server runs                   |
| `spigradle-debug/client/`                         |                 | Where the client runs                   |
