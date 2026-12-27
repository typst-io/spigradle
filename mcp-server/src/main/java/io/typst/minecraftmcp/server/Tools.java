/*
 * Copyright (c) 2026 Spigradle contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package io.typst.minecraftmcp.server;

import io.modelcontextprotocol.modern.McpSchema.CallToolRequest;
import io.modelcontextprotocol.modern.McpSchema.CallToolResult;
import io.modelcontextprotocol.modern.McpSchema.ImageContent;
import io.modelcontextprotocol.modern.McpSchema.TextContent;
import io.modelcontextprotocol.modern.McpSchema.Tool;
import io.modelcontextprotocol.modern.McpSchema.ToolAnnotations;
import io.modelcontextprotocol.modern.server.McpRequestContext;
import io.modelcontextprotocol.modern.server.McpSyncResponse;
import io.modelcontextprotocol.modern.server.feature.McpSyncTool;
import io.modelcontextprotocol.modern.server.feature.McpSyncToolRepository;
import io.modelcontextprotocol.modern.server.feature.ToolsPage;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static io.typst.minecraftmcp.server.Game.JSON;

/**
 * The tools for the AI. Every AI tool sends their descriptions to the model, so they are short.
 *
 * <p>They remember nothing between calls: MCP has no sessions, and an AI tool can share this process between
 * conversations. What goes on from an earlier call takes a cursor.
 */
final class Tools implements McpSyncToolRepository {
    private static final int STATUS_TIMEOUT_MS = 5000;
    // on top of what a call may take by its parameters: the plugin waits up to 30 s for the main thread, and its answer
    // tells whether the call still runs
    private static final int CALL_TIMEOUT_MS = 35_000;
    private static final int STOP_TIMEOUT_MS = 60_000;
    private static final int TICK_MS = 50;
    private static final int POLL_MS = 150;
    private static final int MESSAGE_POLL_MS = 10;
    // most replies come within 0.2 s, but e.g. a command that opens a menu has none
    private static final int REPLY_MS = 500;
    private static final int WAIT_FOR_MS = 5000;
    private static final int SCREEN_MS = 3000;
    private static final int MAX_LOG_LENGTH = 20_000;

    private static final ToolAnnotations READS = hints(true, false);
    private static final ToolAnnotations RECORDS = hints(false, false);
    // can change or delete anything in the game
    private static final ToolAnnotations CHANGES = hints(false, true);

    private interface Handler {
        CallToolResult handle(ObjectNode args) throws ToolException, IOException, InterruptedException;
    }

    private interface JsonHandler {
        JsonNode handle(ObjectNode args) throws ToolException, IOException, InterruptedException;
    }

    private final Game server;
    private final Game client;
    private final List<McpSyncTool> tools;

    Tools(Game server, Game client) {
        this.server = server;
        this.client = client;
        tools = createTools();
    }

    @Override
    public ToolsPage list(McpRequestContext context, String cursor) {
        return ToolsPage.of(tools.stream().map(McpSyncTool::definition).toList());
    }

    @Override
    public McpSyncTool find(McpRequestContext context, String name) {
        return tools.stream().filter(tool -> tool.definition().name().equals(name)).findFirst().orElse(null);
    }

    private List<McpSyncTool> createTools() {
        return List.of(
                json("status", READS, """
                        Whether the server and the client run, with their versions, players, plugins, open screen, log file \
                        and cursors.""", """
                        {}""", this::status),
                json("logs", READS, """
                        The latest log entries of a game, oldest first; also after it has crashed. The fewer entries \
                        there are, the less long ones are cut.""", """
                        {
                          "source": {"type": "string", "enum": ["server", "client"], "default": "server"},
                          "level": {"type": "string", "enum": ["INFO", "WARN", "ERROR"], "default": "INFO", \
                        "description": "The lowest one"},
                          "contains": {"type": "string", "description": "Ignores case"},
                          "since": {"type": ["string", "integer"], "description": "A cursor"},
                          "limit": {"type": "integer", "default": 50}
                        }""", this::logs),
                json("run_command", CHANGES, """
                        Runs a command in the console of the server, and returns what is logged until nothing more comes. \
                        `stop` returns when the server has stopped.""", """
                        {
                          "command": {"type": "string", "description": "Without /"},
                          "collectMs": {"type": "integer", "description": \
                        "Collect for exactly this long, e.g. if the answer comes late"}
                        }""", this::runCommand, "command"),
                json("execute_java", CHANGES, """
                                Runs the body of a Java method on the main thread of the server, and returns its value. A \
                                single expression needs no `return`. The packages of org.bukkit and java.util are imported; \
                                more `import` lines can come first. The classes of all plugins are available. \
                                `wait(ticks);` lets the game go on before the next line, also in loops and in `if`. 20 \
                                ticks are a second. Wait for an outcome with a condition, which ends at once: \
                                `for (int i = 0; i < 100 && !isDone; i++) wait(1);`. A fixed `wait(20)` is only for what \
                                has no condition, e.g. that nothing happens. It waits for the server to start.
                                `client` plays as the player, for a whole scenario in one call: chat(message), \
                                messages(), hasMessage(text), hasScreen(), gui(), click(slot), rightClick(slot), \
                                shiftClick(slot), drop(slot), swap(slot, hotbar), clickWidget(text), type(text), close(), \
                                press(keys...), hold(keys...), release(keys...), look(yaw, pitch), lookAt(x, y, z), \
                                hotbar(slot), state(). They work like the tools below, but the server reacts only at the \
                                next `wait`: `client.chat("/shop"); while (!client.hasScreen()) wait(1); \
                                int seen = client.messages().size(); client.click(13); for (int i = 0; i < 20 && \
                                client.messages().size() == seen; i++) wait(1); return client.messages();`. messages() \
                                are those since the last chat().""", """
                                {
                                  "code": {"type": "string"},
                                  "timeoutMs": {"type": "integer", "default": 10000, "maximum": 120000}
                                }""", this::executeJava, "code"),
                json("events", RECORDS, """
                        Traces events of the server. watch: records the events of `type` from now on until the server stops, \
                        and lists their listeners. read: returns the records, with the values of the getters and whether it was cancelled. \
                        unwatch: stops it for `type`, or for all; do it for frequent types, which push out the others \
                        (`dropped`).""", """
                        {
                          "action": {"type": "string", "enum": ["watch", "read", "unwatch"]},
                          "type": {"type": "string", "description": \
                        "The full class name, e.g. org.bukkit.event.block.BlockBreakEvent"},
                          "since": {"type": ["string", "integer"], "description": "A cursor"},
                          "limit": {"type": "integer", "default": 50}
                        }""", this::events, "action"),
                tool("screenshot", READS, """
                        A picture of the client, to check layout and colors. `gui_read` and `player_state` have the exact \
                        values.""", """
                        {
                          "hud": {"type": "boolean", "default": true},
                          "maxSize": {"type": "integer", "default": 1280, "description": "Of the longer side, in pixels"},
                          "waitForScreen": {"type": "boolean", "default": false, "description": \
                        "Wait up to 3 s until a screen is open, e.g. after a command that opens a menu"}
                        }""", this::screenshot),
                json("gui_read", READS, """
                        The open screen of the client: title, items by slot, and widgets like buttons and text fields.""", """
                        {}""", args -> client.call("gui.read", args, CALL_TIMEOUT_MS)),
                json("gui_action", CHANGES, """
                        Uses the open screen, and returns it afterwards like `gui_read`. click, right_click, shift_click \
                        and drop need `slot`; swap needs `slot` and `hotbar`; click_widget needs `widget`; type puts \
                        `text` into `widget`, or into the lines of a sign.""", """
                        {
                          "action": {"type": "string", "enum": ["click", "right_click", "shift_click", "drop", "swap", \
                        "click_widget", "type", "close"]},
                          "slot": {"type": "integer"},
                          "hotbar": {"type": "integer", "description": "0-8, or 40 for the off hand"},
                          "widget": {"type": ["integer", "string"], "description": "Its index or text"},
                          "text": {"type": "string"}
                        }""", args -> client.call("gui.action", args, CALL_TIMEOUT_MS), "action"),
                json("chat", CHANGES, """
                        send: sends `message` as the player, or runs it as a command if it starts with /, and reads the \
                        reply. read: only reads. Returns what came after the send, or after `since`, incl. system messages \
                        and the action bar, as soon as something comes or after 0.5 s. To go on from there, pass its \
                        `cursor` as `since`: read returns the latest messages without it. The same action bar is shown \
                        once, where it came last, and the others are counted in `repeated`.""", """
                        {
                          "action": {"type": "string", "enum": ["send", "read"]},
                          "message": {"type": "string"},
                          "waitFor": {"type": "string", "description": \
                        "Wait up to 5 s for a message with this text. The others are returned too. read needs `since` for it"},
                          "timeoutMs": {"type": "integer", "maximum": 120000, "description": "To wait for longer"},
                          "since": {"type": ["string", "integer"], "description": \
                        "A `cursor` of this tool, or the `chatCursor` of `status`"},
                          "formatted": {"type": "boolean", "default": false, "description": \
                        "Add the text with its colors as § codes"},
                          "limit": {"type": "integer", "default": 50}
                        }""", this::chat, "action"),
                json("input", CHANGES, """
                                Presses keys and turns the player, and returns the position and the `target` under the crosshair. \
                                press lasts `durationMs`; hold lasts until release.""", """
                                {
                                  "keys": {"type": "array", "items": {"type": "string", "enum": ["forward", "back", "left", \
                                "right", "jump", "sneak", "sprint", "attack", "use", "pick", "drop", "swap_hands", "inventory"]}},
                                  "mode": {"type": "string", "enum": ["press", "hold", "release"], "default": "press"},
                                  "durationMs": {"type": "integer", "default": 50},
                                  "yaw": {"type": "number"},
                                  "pitch": {"type": "number"},
                                  "lookAt": {"type": "object", "properties": {"x": {"type": "number"}, "y": {"type": "number"}, \
                                "z": {"type": "number"}}, "required": ["x", "y", "z"]},
                                  "hotbar": {"type": "integer", "description": "The slot to select, 0-8"}
                                }""",
                        args -> client.call("input", args,
                                args.path("durationMs").asLong(50) + CALL_TIMEOUT_MS)),
                json("player_state", READS, """
                        The player as the client sees it: position, health, inventory, the `target` under the crosshair, \
                        and the HUD: action bar, title, boss bars, sidebar and tab list.""", """
                        {}""", args -> client.call("player.state", args, CALL_TIMEOUT_MS))
        );
    }

    private JsonNode status(ObjectNode args) throws IOException, InterruptedException {
        ObjectNode result = JSON.createObjectNode();
        result.set("server", status(server));
        result.set("client", status(client));
        return result;
    }

    private static ObjectNode status(Game game) throws IOException, InterruptedException {
        ObjectNode result = JSON.createObjectNode();
        try {
            JsonNode status = game.call("status", JSON.createObjectNode(), STATUS_TIMEOUT_MS);
            result.put("connected", true);
            if (status instanceof ObjectNode values) {
                result.setAll(values);
            }
        } catch (ToolException e) {
            result.put("connected", false).put("reason", e.getMessage());
        }
        return result.put("log", game.log().path().toString()).put("logCursor", game.log().cursor());
    }

    private JsonNode logs(ObjectNode args) throws ToolException, IOException {
        GameLog log = (args.path("source").asString("server").equals("client") ? client : server).log();
        if (!Files.exists(log.path())) {
            throw new ToolException("There is no log yet: " + log.path());
        }
        GameLog.Level level = GameLog.Level.valueOf(args.path("level").asString("INFO"));
        String contains = args.path("contains").asString("").toLowerCase(Locale.ROOT);
        GameLog.Page page = log.read(
                args.path("since").asString(GameLog.START),
                Math.max(1, args.path("limit").asInt(50)),
                entry -> entry.level().compareTo(level) >= 0
                        && entry.text().toLowerCase(Locale.ROOT).contains(contains)
        );
        ObjectNode result = JSON.createObjectNode().put("cursor", page.cursor());
        if (page.restarted()) {
            result.put("restarted", true);
        }
        if (page.omitted() > 0) {
            result.put("omitted", page.omitted());
        }
        ArrayNode entries = result.putArray("entries");
        int maxLength = Math.max(500, MAX_LOG_LENGTH / Math.max(1, page.entries().size()));
        page.entries().forEach(entry -> entries.add(GameLog.shorten(entry.text(), maxLength)));
        return result;
    }

    private JsonNode runCommand(ObjectNode args) throws ToolException, InterruptedException {
        boolean stops = args.path("command").asString("").strip().replaceFirst("^/", "").equals("stop");
        long pid = server.pid();
        try {
            JsonNode result = server.call("command.run", args, args.path("collectMs").asLong(300) + CALL_TIMEOUT_MS);
            // a plugin can cancel it
            if (!stops || !result.path("success").asBoolean(true)) {
                return result;
            }
        } catch (GameOffException e) {
            if (!stops || e.reason != GameOffException.Reason.LOST) {
                throw e;
            }
        }
        long end = System.nanoTime() + STOP_TIMEOUT_MS * 1_000_000L;
        while (ProcessHandle.of(pid).isPresent()) {
            if (System.nanoTime() > end) {
                throw new ToolException("The server is still stopping after " + STOP_TIMEOUT_MS + " ms: see `logs`.");
            }
            Thread.sleep(100);
        }
        return JSON.createObjectNode().put("success", true).put("stopped", true);
    }

    private JsonNode executeJava(ObjectNode args) throws ToolException, InterruptedException {
        long remainingMs = args.path("timeoutMs").asLong(10_000);
        long end = System.nanoTime() + remainingMs * 1_000_000L;
        args.put("clientDirectory", client.directory().toAbsolutePath().toString());
        while (true) {
            try {
                return server.call("java.execute", args.put("timeoutMs", remainingMs), remainingMs + CALL_TIMEOUT_MS);
            } catch (GameOffException e) {
                // it may be starting; in the other cases, the code may have run
                if (e.reason != GameOffException.Reason.NOT_RUNNING || System.nanoTime() >= end) {
                    throw e;
                }
            }
            Thread.sleep(POLL_MS);
            remainingMs = Math.max(1, (end - System.nanoTime()) / 1_000_000L);
        }
    }

    private JsonNode events(ObjectNode args) throws ToolException, InterruptedException {
        return server.call("events." + args.remove("action").asString(""), withSeq(args), CALL_TIMEOUT_MS);
    }

    private JsonNode chat(ObjectNode args) throws ToolException, InterruptedException {
        JsonNode since = withSeq(args).get("since");
        String waitFor = args.path("waitFor").asString("");
        // where to look for the reply
        long start = since == null ? 0 : since.asLong();
        if (args.path("action").asString("").equals("send")) {
            if (!args.has("message")) {
                throw new ToolException("`action: send` needs `message`.");
            }
            ObjectNode message = JSON.createObjectNode().set("message", args.get("message"));
            start = client.call("chat.send", message, CALL_TIMEOUT_MS).path("cursor").asLong();
        } else if (since == null && !waitFor.isEmpty()) {
            throw new ToolException("`action: read` needs `since` for `waitFor`, or an old message could match. Pass the "
                    + "`cursor` of your last `chat`, or the `chatCursor` of `status`.");
        }
        long timeoutMs = args.path("timeoutMs").asLong(waitFor.isEmpty() ? REPLY_MS : WAIT_FOR_MS);
        long end = System.nanoTime() + timeoutMs * 1_000_000L;
        boolean isFound;
        while (!(isFound = hasMessage(start, waitFor)) && System.nanoTime() < end) {
            Thread.sleep(MESSAGE_POLL_MS);
        }
        if (isFound) {
            // a reply can have several messages
            Thread.sleep(TICK_MS);
        }
        ObjectNode params = JSON.createObjectNode().put("since", since == null ? start : since.asLong());
        if (args.has("limit")) {
            params.set("limit", args.get("limit"));
        }
        JsonNode page = client.call("chat.read", params, CALL_TIMEOUT_MS);
        ObjectNode result = shorten(page, args.path("formatted").asBoolean(false));
        if (!isFound && !waitFor.isEmpty()) {
            result.put("timedOut", true);
        }
        return result;
    }

    /**
     * Leaves out what is of no use to the AI, which pays for every character.
     */
    private static ObjectNode shorten(JsonNode page, boolean isFormatted) {
        JsonNode all = page.path("messages");
        List<JsonNode> shown = new ArrayList<>();
        // plugins send the same ones again and again
        Set<String> actionBars = new HashSet<>();
        // from the end, so that the last action bar is the one that the player sees
        for (int i = all.size() - 1; i >= 0; i--) {
            JsonNode message = all.get(i);
            if (!message.path("kind").asString("").equals("action_bar")
                    || actionBars.add(message.path(isFormatted ? "formatted" : "text").asString(""))) {
                shown.add(message);
            }
        }
        Collections.reverse(shown);

        ObjectNode result = page.deepCopy().asObject();
        ArrayNode messages = result.putArray("messages");
        for (JsonNode message : shown) {
            ObjectNode json = messages.addObject();
            json.set("kind", message.path("kind"));
            json.set("text", message.path("text"));
            if (isFormatted) {
                json.set("formatted", message.path("formatted"));
            }
        }
        if (shown.size() < all.size()) {
            result.put("repeated", all.size() - shown.size());
        }
        return result;
    }

    private boolean hasMessage(long since, String contains) throws ToolException, InterruptedException {
        ObjectNode params = JSON.createObjectNode().put("since", since).put("contains", contains);
        for (JsonNode message : client.call("chat.read", params, CALL_TIMEOUT_MS).path("messages")) {
            // plugins show things in the action bar all the time: it's no reply
            if (!contains.isEmpty() || !message.path("kind").asString("").equals("action_bar")) {
                return true;
            }
        }
        return false;
    }

    private static ObjectNode withSeq(ObjectNode args) throws ToolException {
        JsonNode since = args.get("since");
        if (since == null) {
            return args;
        }
        try {
            // an AI may send it as a string
            return args.put("since", Long.parseLong(since.asString("")));
        } catch (NumberFormatException e) {
            throw new ToolException("`" + since.asString("") + "` isn't a cursor of `events` or `chat`.");
        }
    }

    private CallToolResult screenshot(ObjectNode args) throws ToolException, IOException, InterruptedException {
        JsonNode waits = args.remove("waitForScreen");
        boolean isMissing = waits != null && waits.asBoolean(false) && !waitForScreen();
        JsonNode image = client.call("screenshot", args, CALL_TIMEOUT_MS);
        CallToolResult.Builder result = CallToolResult.builder().addContent(ImageContent.builder(
                image.path("data").asString(""), image.path("mimeType").asString("image/png")).build());
        if (isMissing) {
            result.addContent(text("No screen was opened within " + SCREEN_MS + " ms."));
        }
        return result.build();
    }

    private boolean waitForScreen() throws ToolException, InterruptedException {
        long end = System.nanoTime() + SCREEN_MS * 1_000_000L;
        while (!client.call("status", JSON.createObjectNode(), STATUS_TIMEOUT_MS).path("screen").isObject()) {
            if (System.nanoTime() >= end) {
                return false;
            }
            Thread.sleep(MESSAGE_POLL_MS);
        }
        return true;
    }

    private static McpSyncTool json(
            String name, ToolAnnotations hints, String description, String parameters, JsonHandler handler,
            String... required
    ) {
        return tool(name, hints, description, parameters,
                args -> CallToolResult.builder().addContent(text(handler.handle(args).toString())).build(), required);
    }

    private static McpSyncTool tool(
            String name, ToolAnnotations hints, String description, String parameters, Handler handler,
            String... required
    ) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", JSON.readValue(parameters, Map.class));
        if (required.length > 0) {
            schema.put("required", List.of(required));
        }
        // tells the AI about a misspelled parameter
        schema.put("additionalProperties", false);
        return McpSyncTool.of(
                Tool.builder(name, schema).description(description).annotations(hints).build(),
                (context, request) -> McpSyncResponse.result(call(handler, request))
        );
    }

    private static CallToolResult call(Handler handler, CallToolRequest request) {
        String error;
        try {
            Map<String, Object> args = request.arguments() == null ? Map.of() : request.arguments();
            return handler.handle(JSON.valueToTree(args));
        } catch (ToolException e) {
            error = e.getMessage();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            error = "Cancelled";
        } catch (IOException | RuntimeException e) {
            error = e.toString();
        }
        return CallToolResult.builder().addContent(text(error)).isError(true).build();
    }

    private static TextContent text(String text) {
        return TextContent.builder(text).build();
    }

    private static ToolAnnotations hints(boolean readOnly, boolean destructive) {
        return ToolAnnotations.builder()
                .readOnlyHint(readOnly)
                // means nothing for a tool that only reads
                .destructiveHint(readOnly ? null : destructive)
                .openWorldHint(false)
                .build();
    }
}
