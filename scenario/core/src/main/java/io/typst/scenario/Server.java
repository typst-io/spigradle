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

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.List;
import java.util.stream.Collectors;

/**
 * The running server.
 */
public final class Server {
    private final Game game;
    private boolean isWatching;

    Server(Game game) {
        this.game = game;
    }

    /**
     * Runs a command as the console, and returns its output. It throws if there is no such command, or if it fails with an
     * exception.
     */
    public String command(String command) {
        JsonObject params = new JsonObject();
        params.addProperty("command", command);
        JsonObject result = game.call("command.run", params);
        String output = Values.withoutColors(result.getAsJsonArray("output").asList().stream()
                .map(JsonElement::getAsString).collect(Collectors.joining("\n")));
        if (!result.get("success").getAsBoolean()) {
            throw new ScenarioException("The command didn't run: " + command + "\n" + output);
        }
        return output;
    }

    /**
     * Runs the body of a Java method on the main thread, with the Bukkit API and the classes of all the plugins, and
     * returns what it returns. An enum or a player comes as its name.
     */
    public Object java(String code) {
        return game.executeJava(code, System.getProperty("scenario.plugin"));
    }

    /**
     * Records the events of the type from now on, e.g. {@code BlockBreakEvent}, also of a plugin. The list goes on filling.
     * Its events have {@code type(), cancelled(), cancelledBy(), mainThread(), values()}: {@code values().get("getBlock")}.
     */
    public List<Event> watch(String event) {
        isWatching = true;
        JsonObject watched = game.call("events.watch", typeOf(event));
        return LiveList.of(game, "events", watched.get("type").getAsString(), watched, it -> new Event((String) it.get("type"),
                Boolean.TRUE.equals(it.get("cancelled")), Values.listOf(it.get("cancelledBy")),
                Boolean.TRUE.equals(it.get("mainThread")), Values.mapOf(it.get("values"))));
    }

    /**
     * Stops recording the event. The end of the scenario does it too.
     */
    public void unwatch(String event) {
        game.call("events.unwatch", typeOf(event));
    }

    static JsonObject typeOf(String type) {
        JsonObject params = new JsonObject();
        params.addProperty("type", type);
        return params;
    }

    /**
     * Leaves nothing of the scenario behind.
     */
    void finish() {
        if (isWatching) {
            game.call("events.unwatch", new JsonObject());
        }
    }
}
