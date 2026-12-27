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

import com.google.gson.JsonObject;
import io.typst.minecraftmcp.bridge.BridgeServer;
import io.typst.minecraftmcp.bridge.Journal;
import io.typst.minecraftmcp.bridge.RpcException;
import io.typst.minecraftmcp.bridge.RpcHandler;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Answers like {@code paper-mcp} and {@code fabric-mcp}, with the HTTP server that they use.
 */
final class FakeGame implements AutoCloseable {
    // 1x1 px
    static final String PNG = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==";

    final Map<String, RpcHandler> handlers = new ConcurrentHashMap<>();
    final Journal events = new Journal(100);
    final Set<String> watched = ConcurrentHashMap.newKeySet();
    final Journal chat = new Journal(100);
    volatile boolean ready = true;
    volatile Map<String, String> screen;

    private final BridgeServer server;

    private FakeGame(Path discovery) throws IOException {
        handlers.put("status", params -> {
            JsonObject status = new JsonObject();
            status.addProperty("ready", ready);
            status.addProperty("inWorld", ready);
            status.addProperty("eventCursor", events.cursor());
            status.addProperty("chatCursor", chat.cursor());
            if (screen != null) {
                JsonObject json = new JsonObject();
                screen.forEach(json::addProperty);
                status.add("screen", json);
            }
            return status;
        });
        handlers.put("events.watch", params -> {
            String type = params.getString("type");
            if (!type.contains(".")) {
                throw new RpcException("Unknown class: " + type);
            }
            watched.add(type);
            return Map.of("type", type, "cursor", events.cursor(), "listeners", List.of());
        });
        handlers.put("events.unwatch", params -> {
            watched.clear();
            return Map.of("watching", watched);
        });
        handlers.put("events.read", params -> events.read("events", params.getLong("since", 0),
                params.getInt("limit", 50), event -> true));
        handlers.put("chat.send", params -> {
            long cursor = chat.cursor();
            say(params.getString("message"));
            return Map.of("cursor", cursor);
        });
        handlers.put("chat.read", params -> {
            String contains = params.getString("contains", "");
            return chat.read("messages", params.getLong("since", 0), params.getInt("limit", 50),
                    message -> message.get("text").getAsString().contains(contains));
        });
        handlers.put("command.run", params -> Map.of("success", true, "output", List.of(params.getString("command"))));
        handlers.put("java.execute", params -> {
            throw new RpcException("cannot find symbol: " + params.getString("code"));
        });
        handlers.put("java.cancel", params -> Map.of());
        handlers.put("screenshot", params -> Map.of("mimeType", "image/png", "data", PNG, "width", 1, "height", 1));
        handlers.put("gui.read", params -> Map.of("open", false));
        RpcHandler echo = params -> params.json();
        handlers.put("gui.action", echo);
        handlers.put("input", echo);
        handlers.put("player.state", echo);
        server = BridgeServer.start(discovery, handlersView());
    }

    /**
     * @param directory where the game runs
     */
    static FakeGame start(Path directory) throws IOException {
        return new FakeGame(directory.resolve(BridgeServer.FILE_NAME));
    }

    /**
     * Lets a test replace the handlers of a running server.
     */
    private Map<String, RpcHandler> handlersView() {
        Map<String, RpcHandler> view = new ConcurrentHashMap<>();
        handlers.keySet().forEach(method -> view.put(method, params -> handlers.get(method).handle(params)));
        return view;
    }

    /**
     * Records an event if it's watched, like the plugin does.
     */
    void fire(String type, String block) {
        if (watched.contains(type)) {
            JsonObject event = new JsonObject();
            event.addProperty("type", type);
            event.addProperty("block", block);
            events.add(event);
        }
    }

    void say(String text) {
        say("system", text);
    }

    void say(String kind, String text) {
        JsonObject message = new JsonObject();
        message.addProperty("kind", kind);
        message.addProperty("text", text);
        message.addProperty("formatted", "§a" + text);
        chat.add(message);
    }

    @Override
    public void close() {
        server.close();
    }
}
