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
import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/**
 * A running client, which plays as its player.
 */
public final class Client {
    // the mod doesn't remember more of the chat, and as many titles and action bars
    private static final int MAX_MESSAGES = 2000;
    private static final int MAX_KINDS = 4;

    private static final long TICK_NANOS = 50_000_000;

    private final Game game;
    private final String name;
    // whether the server has the plugin, which answers the markers
    private final boolean hasPlugin;
    // what is before them has reached the server and the client
    private long syncedCall = -1;
    private long syncedAt;
    // where the scenario has started
    private final long start;
    private long since;
    private int screenshots;
    private boolean isHolding;
    private boolean isWatching;
    private boolean hasSeenMenu;

    Client(Game game, String name, long chatCursor, boolean hasPlugin) {
        this.game = game;
        this.name = name;
        this.hasPlugin = hasPlugin;
        this.start = chatCursor;
        this.since = chatCursor;
    }

    String name() {
        return name;
    }

    /**
     * Saves what the player sees as an image, and returns its file.
     */
    public Path screenshot() {
        JsonObject image = readScreen("screenshot", new JsonObject());
        Path file;
        try {
            // running the scenario again takes it again, so nothing of it has to stay in the project
            file = Files.createTempFile(Main.scenarioName() + "-" + name + "-" + ++screenshots + "-", ".png");
            Files.write(file, Base64.getDecoder().decode(image.get("data").getAsString()));
        } catch (IOException e) {
            throw new ScenarioException("The screenshot can't be saved: " + e, e);
        }
        return file;
    }

    /**
     * Sends a chat message, or runs a command if it starts with {@code /}.
     */
    public void chat(String text) {
        JsonObject params = new JsonObject();
        params.addProperty("message", text);
        call("chat.send", params);
        syncAfterActing();
    }

    /**
     * Writes into the open sign, book or text field, e.g. the name in an anvil, and replaces what is there. The lines of a
     * sign are split by {@code \n}. {@code press("escape")} finishes a sign. If there are several fields, hover over one and
     * press {@code left_click} before.
     */
    public void input(String text) {
        JsonObject params = new JsonObject();
        params.addProperty("text", text);
        actOnScreen("screen.input", params);
    }

    /**
     * What the tab key suggests after the text, e.g. {@code complete("/shop ")}.
     */
    public List<String> complete(String text) {
        JsonObject params = new JsonObject();
        params.addProperty("text", text);
        return Values.listOf(Values.ofJson(read("chat.complete", params).get("suggestions")));
    }

    /**
     * Runs the body of a Java method on the main thread of the client, with the classes of Minecraft, and returns what it
     * returns.
     */
    public Object java(String code) {
        syncBeforeReading();
        Object value;
        try {
            value = game.executeJava(code, null);
        } catch (ScenarioException e) {
            requireOnline();
            throw e;
        }
        syncAfterActing();
        return value;
    }

    /**
     * What the player has received since the start or the last {@link #clearMessages}: the chat, the messages of the server,
     * the titles and the action bar, without colors. {@code contains("text")} is true if the text is in one of them.
     */
    public List<String> messages() {
        syncBeforeReading();
        JsonObject page = readMessages(since);
        // the titles and the action bars are counted apart from the chat
        if (page.has("dropped") || page.has("droppedLanes")) {
            throw new ScenarioException(name + " got more than " + MAX_MESSAGES + " messages, so the first ones are lost. "
                    + "Call clearMessages() before");
        }
        return new Messages(textsOf(page));
    }

    /**
     * Ignores the messages that have come until now.
     */
    public void clearMessages() {
        syncBeforeReading();
        since = requireOnline().get("chatCursor").getAsLong();
    }

    /**
     * What the player has open now: {@code isOpen(), type(), title(), slots(), slot(13), widgets(), carried()}. An item has
     * {@code slot(), id(), count(), name(), lore(), inventory()}: the last one is true for the slots of the player behind the
     * menu. An empty slot is null. A widget has {@code type(), text(), active(), value()}.
     */
    public Screen screen() {
        Map<String, Object> screen = Values.mapOf(Values.ofJson(readScreen("screen.read", new JsonObject())));
        List<Map<String, Object>> widgets = Values.listOf(screen.get("widgets"));
        boolean isOpen = Boolean.TRUE.equals(screen.get("open"));
        hasSeenMenu |= isOpen;
        return new Screen(isOpen, (String) screen.get("type"), (String) screen.get("title"),
                itemsOf(screen.get("slots")), widgets.stream().map(it -> new Widget((String) it.get("type"), (String) it.get("text"),
                Boolean.TRUE.equals(it.get("active")), it.get("value"))).toList(),
                screen.get("carried") == null ? null : itemOf(Values.mapOf(screen.get("carried"))));
    }

    /**
     * Moves the mouse onto the slot of the open menu, where it stays, for a click or for a screenshot with the tooltip.
     * {@code hover(OUTSIDE)} is next to the menu.
     */
    public void hover(int slot) {
        JsonObject params = new JsonObject();
        params.addProperty("slot", slot);
        hover(params);
        hasSeenMenu = true;
    }

    /**
     * Moves the mouse onto the button or the text field with the text, or onto the message in the chat if no menu is open.
     */
    public void hover(String text) {
        JsonObject params = new JsonObject();
        params.addProperty("text", text);
        params.addProperty("since", since);
        hover(params);
    }

    private void hover(JsonObject params) {
        readScreen("mouse.hover", params);
        // it has waited for the menu, so a click doesn't have to
        syncedCall = Game.calls();
        syncedAt = System.nanoTime();
    }

    /**
     * Presses the keys together once: {@code left_click}, {@code right_click}, {@code shift} and {@code ctrl} for a menu, where
     * the mouse is; {@code escape}, which closes it; and {@code forward, back, left, right, jump, sneak, sprint, attack, use,
     * pick, drop, swap_hands, inventory, hotbar.1} to {@code hotbar.9}.
     */
    public void press(String... keys) {
        if (keys.length == 0) {
            throw new IllegalArgumentException("press needs a key");
        }
        actOnScreen("keys", keysOf(keys, "press"));
    }

    /**
     * Keeps the keys down until {@link #release}, and goes on right away, e.g. to wait with {@code eventually}.
     */
    public void hold(String... keys) {
        if (keys.length == 0) {
            throw new IllegalArgumentException("hold needs a key");
        }
        isHolding = true;
        actOnScreen("keys", keysOf(keys, "hold"));
    }

    /**
     * Lets go of the keys, or of all.
     */
    public void release(String... keys) {
        actOnScreen("keys", keysOf(keys, "release"));
    }

    private static JsonObject keysOf(String[] keys, String mode) {
        JsonArray names = new JsonArray();
        for (String key : keys) {
            names.add(key);
        }
        JsonObject params = new JsonObject();
        params.add("keys", names);
        params.addProperty("mode", mode);
        return params;
    }

    /**
     * Turns the player to the position. {@code 1.5, 64.5, 2.5} is the middle of the block at 1, 64, 2.
     */
    public void lookAt(double x, double y, double z) {
        JsonObject params = new JsonObject();
        params.addProperty("x", x);
        params.addProperty("y", y);
        params.addProperty("z", z);
        syncBeforeReading();
        call("look", params);
        syncAfterActing();
    }

    /**
     * The player now: {@code x(), y(), z(), yaw(), pitch(), dimension(), gameMode(), health(), food(), selectedSlot(),
     * inventory()}, {@code target()} with {@code block(), entity(), name(), x(), y(), z(), face()}, {@code sidebar()} with
     * {@code title(), lines()}, {@code bossBars()} with {@code name(), progress()}, {@code tabHeader()} and
     * {@code tabFooter()}. What isn't there is null.
     */
    public State state() {
        Map<String, Object> state = Values.mapOf(Values.ofJson(read("player.state", new JsonObject())));
        List<Map<String, Object>> bossBars = Values.listOf(state.get("bossBars"));
        return new State(numberOf(state, "x"), numberOf(state, "y"), numberOf(state, "z"), numberOf(state, "yaw"),
                numberOf(state, "pitch"), (String) state.get("dimension"), (String) state.get("gameMode"),
                numberOf(state, "health"), (int) numberOf(state, "food"), (int) numberOf(state, "selectedSlot"),
                itemsOf(state.get("inventory")), targetOf(state.get("target")), sidebarOf(state.get("sidebar")),
                bossBars.stream().map(it -> new State.BossBar((String) it.get("name"), numberOf(it, "progress"))).toList(),
                (String) state.get("tabHeader"), (String) state.get("tabFooter"));
    }

    private static State.Target targetOf(Object value) {
        if (value == null) {
            return null;
        }
        Map<String, Object> target = Values.mapOf(value);
        return new State.Target((String) target.get("block"), (String) target.get("entity"), (String) target.get("name"),
                numberOf(target, "x"), numberOf(target, "y"), numberOf(target, "z"), (String) target.get("face"));
    }

    private static State.Sidebar sidebarOf(Object value) {
        if (value == null) {
            return null;
        }
        Map<String, Object> sidebar = Values.mapOf(value);
        return new State.Sidebar((String) sidebar.get("title"), Values.listOf(sidebar.get("lines")));
    }

    private static List<Item> itemsOf(Object values) {
        List<Map<String, Object>> items = Values.listOf(values);
        return items.stream().map(Client::itemOf).toList();
    }

    private static Item itemOf(Map<String, Object> item) {
        return new Item(item.get("slot") instanceof Integer slot ? slot : -1, (String) item.get("id"), (Integer) item.get("count"),
                (String) item.get("name"), Values.listOf(item.get("lore")), Boolean.TRUE.equals(item.get("inventory")));
    }

    private static double numberOf(Map<String, Object> values, String name) {
        return ((Number) values.get(name)).doubleValue();
    }

    /**
     * Records the packets of the type that the player sends or gets from now on, e.g.
     * {@code ClientboundLevelParticlesPacket}, for what no event tells: particles, sounds, fake entities. The list goes on
     * filling. Its packets have {@code type(), values()}: {@code values().get("getParticle")}.
     */
    public List<Packet> watch(String packet) {
        isWatching = true;
        return LiveList.of(game, "packets", packet, read("packets.watch", Server.typeOf(packet)),
                it -> new Packet((String) it.get("type"), Values.mapOf(it.get("values"))));
    }

    /**
     * Stops recording the packet. The end of the scenario does it too.
     */
    public void unwatch(String packet) {
        read("packets.unwatch", Server.typeOf(packet));
    }

    /**
     * Leaves nothing of the scenario behind.
     */
    void finish() {
        try {
            if (isHolding) {
                game.call("keys", keysOf(new String[0], "release"));
            }
        } finally {
            if (isWatching) {
                game.call("packets.unwatch", new JsonObject());
            }
        }
    }

    private JsonObject read(String method, JsonObject params) {
        syncBeforeReading();
        return call(method, params);
    }

    /**
     * Reads or uses the open screen, which works before the player has joined too: the server may ask something first, e.g.
     * whether to install its resource pack. There is no player then whose packets could be waited for.
     */
    private JsonObject readScreen(String method, JsonObject params) {
        try {
            // the menu may still be on its way
            syncBeforeReading();
        } catch (ScenarioException e) {
            if (!isBeforeJoining()) {
                throw e;
            }
        }
        try {
            return game.call(method, params);
        } catch (ScenarioException e) {
            if (!isBeforeJoining()) {
                requireOnline();
            }
            throw e;
        }
    }

    private void actOnScreen(String method, JsonObject params) {
        readScreen(method, params);
        syncAfterActing();
    }

    private boolean isBeforeJoining() {
        JsonObject status = game.call("status", new JsonObject());
        return !status.get("inWorld").getAsBoolean() && !status.has("disconnected");
    }

    /**
     * Waits for what the server has sent until now, e.g. a menu that its code has opened. What has just been waited for
     * after an action isn't again, so that two clicks can follow each other fast.
     */
    private void syncBeforeReading() {
        if (Game.calls() != syncedCall || System.nanoTime() - syncedAt > TICK_NANOS) {
            sync();
        }
    }

    /**
     * Waits until the server has handled the action, and the client has got what came of it.
     */
    private void syncAfterActing() {
        try {
            sync();
        } catch (ScenarioException e) {
            if (game.call("status", new JsonObject()).get("inWorld").getAsBoolean()) {
                throw e;
            }
            // the action has made the player leave, which the next function tells
        }
    }

    private void sync() {
        JsonObject params = new JsonObject();
        params.addProperty("plugin", hasPlugin);
        call("sync", params);
        syncedCall = Game.calls();
        syncedAt = System.nanoTime();
    }

    /**
     * The messages since the scenario has started, as far as they are remembered, also after the player has left.
     */
    List<String> latestMessages() {
        return textsOf(readMessages(start));
    }

    private JsonObject readMessages(long since) {
        JsonObject params = new JsonObject();
        params.addProperty("since", since);
        params.addProperty("limit", MAX_MESSAGES * MAX_KINDS);
        return game.call("chat.read", params);
    }

    private static List<String> textsOf(JsonObject page) {
        List<String> texts = new ArrayList<>();
        for (JsonElement message : page.getAsJsonArray("messages")) {
            texts.add(Values.withoutColors(message.getAsJsonObject().get("text").getAsString()));
        }
        return texts;
    }

    private JsonObject call(String method, JsonObject params) {
        try {
            return game.call(method, params);
        } catch (ScenarioException e) {
            // it says why the player isn't there
            requireOnline();
            throw e;
        }
    }

    /**
     * Unlike {@link #requireOnline}, it lets a player join who has nothing to answer.
     *
     * @throws ScenarioException if nothing can happen to the player anymore, or not before a button is clicked
     */
    void requirePlayer() {
        JsonObject status;
        try {
            status = game.call("status", new JsonObject());
        } catch (ScenarioException e) {
            if (game.isRunning()) {
                // it's only busy, e.g. with loading a resource pack
                return;
            }
            throw e;
        }
        if (status.has("disconnected") || status.has("question")) {
            requireOnline(status);
            // a player who is in a world may be asked too
            throw new ScenarioException("The server waits for an answer of " + name + ": " + describeQuestion(status)
                    + ". Click one with hover(\"text\") and press(\"left_click\")");
        }
    }

    /**
     * @return the status of the client
     * @throws ScenarioException if the player isn't on a server
     */
    JsonObject requireOnline() {
        JsonObject status = game.call("status", new JsonObject());
        requireOnline(status);
        return status;
    }

    private void requireOnline(JsonObject status) {
        if (status.get("inWorld").getAsBoolean()) {
            return;
        }
        if (status.has("disconnected")) {
            throw new ScenarioException(name + " was disconnected: " + status.get("disconnected").getAsString());
        }
        throw new ScenarioException(name + " isn't on the server" + (status.has("screen") ? ": " + describeQuestion(status) : "")
                + ". Before the player has joined, only screen(), screenshot(), hover(\"text\"), press and input work. "
                + "Click what the screen asks for, and wait with eventually(seconds(30), () -> !client(\"" + name
                + "\").screen().isOpen())");
    }

    /**
     * The open screen, with its buttons if the server waits for the player to click one.
     */
    private static String describeQuestion(JsonObject status) {
        return describe(status.getAsJsonObject("screen")) + " is open"
                + (status.has("question") ? ", with the buttons " + Values.ofJson(status.get("question")) : "");
    }

    private static String describe(JsonObject screen) {
        return screen.get("type").getAsString() + " \"" + screen.get("title").getAsString() + '"';
    }

    /**
     * The open screen for a person, e.g. {@code ContainerScreen "Shop"}. An AI often goes on with the menu of the run before.
     */
    String describeScreen() {
        JsonObject screen = game.call("status", new JsonObject()).getAsJsonObject("screen");
        if (screen == null) {
            return hasSeenMenu ? "closed" : "closed (every run starts with the menu closed, so open it first)";
        }
        return describe(screen);
    }
}
