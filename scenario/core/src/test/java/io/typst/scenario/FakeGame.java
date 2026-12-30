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

package io.typst.scenario;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import io.typst.scenario.bridge.BridgeServer;
import io.typst.scenario.bridge.Journal;
import io.typst.scenario.bridge.Params;
import io.typst.scenario.bridge.RpcException;
import io.typst.scenario.bridge.RpcHandler;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;

/**
 * The real bridge without a game behind it. {@code java.execute} returns the code itself, or a value for some codes.
 */
final class FakeGame implements AutoCloseable {
    final Path directory;
    final List<String> calls = new CopyOnWriteArrayList<>();
    final List<String> actions = new CopyOnWriteArrayList<>();
    final Journal chat = new Journal(2000);
    final CountDownLatch cancelled = new CountDownLatch(1);
    volatile String disconnected;
    // the server asks something before the player joins, until its button is clicked
    volatile boolean isAsking;
    volatile boolean isAskingInWorld;
    // the player joins, and has nothing to answer
    volatile boolean isJoining;
    private volatile boolean hasAnswered;
    volatile boolean syncedWithPlugin;
    volatile boolean isScreenOpen = true;
    // the last scenario has left the player dead
    volatile boolean isDead;
    private volatile boolean isRespawning;
    // how often the status still tells of the loading screen, which the respawn opens
    private volatile int looksWhileLoading;
    private final BridgeServer server;

    FakeGame(Path directory, String username) throws IOException {
        this.directory = Files.createDirectories(directory);
        Files.createDirectories(directory.resolve("logs"));
        Files.writeString(directory.resolve("logs/latest.log"), "[12:00:00 INFO]: before\n");
        say("before the scenario");
        Map<String, RpcHandler> handlers = new HashMap<>();
        handlers.put("status", params -> {
            JsonObject status = new JsonObject();
            status.addProperty("username", username);
            status.addProperty("inWorld", isInWorld());
            // like Gson, which leaves out the nulls of a record
            if (disconnected != null) {
                status.addProperty("disconnected", disconnected);
            }
            status.addProperty("chatCursor", chat.cursor());
            JsonObject screen = new JsonObject();
            boolean isQuestion = isAsking || isAskingInWorld;
            boolean isLoading = looksWhileLoading > 0;
            looksWhileLoading -= isLoading ? 1 : 0;
            screen.addProperty("type", isQuestion ? "PackConfirmScreen" : isJoining ? "ConnectScreen" : isLoading ? "LevelLoadingScreen"
                    : "ContainerScreen");
            screen.addProperty("title", isQuestion ? "Resource pack" : isJoining ? "Connecting" : "Shop");
            if (isScreenOpen || isQuestion || isLoading) {
                status.add("screen", screen);
            }
            if (isQuestion) {
                JsonArray buttons = new JsonArray();
                buttons.add("Proceed");
                buttons.add("Disconnect");
                status.add("question", buttons);
            }
            return status;
        });
        handlers.put("reset", params -> {
            isScreenOpen = false;
            isRespawning = isDead;
            return Map.of("respawned", isDead);
        });
        for (String method : List.of("keys", "look", "mouse.hover", "screen.input")) {
            handlers.put(method, params -> {
                if (params.json().toString().contains("Nope")) {
                    throw new RpcException("PackConfirmScreen has no button or text field 'Nope', there are: [Proceed]");
                }
                actions.add(method + " " + params.json());
                if (isAsking && params.json().toString().contains("left_click")) {
                    isAsking = false;
                    isScreenOpen = false;
                    hasAnswered = true;
                }
                return Map.of();
            });
        }
        handlers.put("screen.read", params -> looksWhileLoading > 0 ? Map.of("open", true, "type", "LevelLoadingScreen", "widgets", List.of())
                : hasAnswered ? Map.of("open", false, "widgets", List.of()) : JsonParser.parseString(isAsking ? """
                {"open": true, "type": "PackConfirmScreen", "title": "Resource pack",
                "widgets": [{"type": "button", "text": "Proceed", "active": true}]}""" : """
                {"open": true, "type": "ContainerScreen", "title": "Shop", "carried": {"id": "minecraft:dirt", "count": 1},
                "slots": [{"slot": 13, "inventory": false, "id": "minecraft:stone", "count": 5, "name": "§eStone", "lore": ["§7Old"]},
                {"slot": 36, "inventory": true, "id": "minecraft:stick", "count": 1}],
                "widgets": [{"type": "button", "text": "Buy", "active": false},
                {"type": "text_field", "text": "Name", "active": true, "value": "Bob"}]}"""));
        // without the nulls
        handlers.put("player.state", params -> JsonParser.parseString("""
                {"x": 1.5, "y": 64, "z": 2, "yaw": 0, "pitch": 0, "dimension": "minecraft:overworld", "gameMode": "survival",
                "health": 20.0, "food": 20, "selectedSlot": 3, "bossBars": [{"name": "Dragon", "progress": 0.5}],
                "inventory": [{"slot": 0, "inventory": true, "id": "minecraft:stone", "count": 64}],
                "target": {"block": "minecraft:dirt", "x": 0, "y": 63, "z": 2, "face": "north"},
                "sidebar": {"title": "Kills", "lines": ["alice 3"]}}"""));
        handlers.put("chat.complete", params -> Map.of("suggestions", List.of("refund")));
        for (String kind : List.of("events", "packets")) {
            Journal records = new Journal(1000);
            handlers.put(kind + ".watch", params -> {
                long cursor = records.cursor();
                int count = params.getString("type").equals("ServerTickStartEvent") ? 1001 : 1;
                for (int i = 0; i < count; i++) {
                    records.add(JsonParser.parseString("""
                            {"type": "%s", "cancelled": true, "cancelledBy": ["Lands"], "values": {"getX": 3}}"""
                            .formatted(params.getString("type"))).getAsJsonObject());
                }
                return Map.of("type", params.getString("type"), "cursor", cursor);
            });
            handlers.put(kind + ".read", params -> records.read(kind, params.getLong("since", 0), params.getInt("limit", 50), it -> true));
            handlers.put(kind + ".unwatch", params -> Map.of());
        }
        handlers.put("sync", params -> {
            if (!isInWorld()) {
                throw new RpcException("The player isn't in a world");
            }
            syncedWithPlugin = params.getBoolean("plugin", false);
            if (isRespawning) {
                // the answer of the server has come
                isRespawning = false;
                isDead = false;
                looksWhileLoading = 3;
                say("Welcome back");
            }
            return Map.of();
        });
        handlers.put("chat.send", params -> {
            if (!isInWorld()) {
                throw new RpcException("The player isn't in a world");
            }
            if (isDead) {
                throw new RpcException("The player is dead, so the server ignores it. Respawn first");
            }
            String message = params.getString("message");
            if (message.equals("/leave")) {
                disconnected = "Kicked for spamming";
            }
            say("You said " + message);
            return Map.of("cursor", chat.cursor());
        });
        handlers.put("chat.read", params -> chat.read("messages", params.getLong("since", 0), params.getInt("limit", 50), it -> true));
        handlers.put("screenshot", params -> Map.of("data", Base64.getEncoder().encodeToString(new byte[]{1, 2, 3})));
        handlers.put("command.run", params -> {
            JsonArray output = new JsonArray();
            output.add("ran " + params.getString("command"));
            output.add("second line");
            JsonObject result = new JsonObject();
            result.addProperty("success", !params.getString("command").equals("nope"));
            result.add("output", output);
            return result;
        });
        handlers.put("ticks.wait", params -> {
            Thread.sleep(params.getInt("ticks") * 50L);
            return Map.of();
        });
        handlers.put("java.cancel", params -> {
            cancelled.countDown();
            return Map.of();
        });
        handlers.put("java.execute", params -> {
            JsonObject result = new JsonObject();
            result.add("value", run(params.getString("code")));
            return result;
        });
        Map<String, RpcHandler> logged = new HashMap<>();
        handlers.forEach((name, handler) -> logged.put(name, params -> {
            // like the client, which does them around it
            boolean isBefore = params.getBoolean("syncBefore", false);
            boolean isAfter = params.getBoolean("syncAfter", false);
            Params sync = new Params(new JsonObject());
            if (params.has("syncBefore")) {
                sync.json().add("plugin", params.json().get("plugin"));
                List.of("syncBefore", "syncAfter", "plugin").forEach(params.json()::remove);
            }
            if (isBefore) {
                logged.get("sync").handle(sync);
            }
            calls.add(name);
            Object result = handler.handle(params);
            if (isAfter && isInWorld()) {
                logged.get("sync").handle(sync);
            }
            return result;
        }));
        server = BridgeServer.start(directory.resolve(BridgeServer.FILE_NAME), logged);
    }

    private JsonElement run(String code) throws Exception {
        switch (code) {
            case "null" -> {
                return JsonNull.INSTANCE;
            }
            case "3" -> {
                return new JsonPrimitive(3);
            }
            case "error" -> throw new RpcException("java.lang.NullPointerException\n  at line 1 of the code");
            case "log" -> Files.writeString(directory.resolve("logs/latest.log"), """
                    [12:00:01 INFO]: fine
                    [12:00:01 ERROR]: Could not pass event
                    java.lang.NullPointerException: oops
                    \tat shop.Shop.buy(Shop.java:3)
                    [12:00:02 INFO]: fine
                    """, java.nio.file.StandardOpenOption.APPEND);
            case "spam" -> {
                for (int i = 0; i < 2500; i++) {
                    say("spam " + i);
                }
            }
            case "titles" -> {
                for (int i = 0; i < 2500; i++) {
                    JsonObject title = new JsonObject();
                    title.addProperty("text", "title " + i);
                    chat.add(title, "title");
                }
            }
            case "hang" -> cancelled.await();
            default -> {
                // it's returned
            }
        }
        return new JsonPrimitive(code);
    }

    private boolean isInWorld() {
        return disconnected == null && !isAsking && !isJoining;
    }

    void say(String text) {
        JsonObject message = new JsonObject();
        message.addProperty("text", text);
        chat.add(message);
    }

    @Override
    public void close() {
        server.close();
    }
}
