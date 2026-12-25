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

package io.typst.minecraftmcp.paper;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.bukkit.Location;

import java.util.ArrayList;
import java.util.List;

/**
 * The {@code client} of the snippets: what a snippet does and sees as the player, with the mod in the client.
 *
 * <p>No method waits for the server, whose main thread it blocks until the client has done it. The server reacts when the
 * snippet pauses at a {@code wait(ticks)}.
 */
public final class SnippetClient {
    private static final int MAX_MESSAGES = 1000;
    private static final long TICK_NANOS = 50_000_000;
    private static final int MAX_TICKS_TO_MAKE_UP = 3;

    private final ClientConnection connection;
    // the cursor that the messages are read from
    private volatile long messagesSince;
    private volatile long calledAt = System.nanoTime();

    SnippetClient(ClientConnection connection) {
        this.connection = connection;
    }

    /**
     * Skips the messages from before the snippet. Has to be called before it runs, not on the main thread.
     */
    void skipOldMessages() {
        try {
            messagesSince = readMessages("", 0).get("cursor").getAsLong();
        } catch (IllegalStateException e) {
            // the client may start while the snippet waits for it, and has no old messages then
            messagesSince = 0;
        }
    }

    /**
     * If the calls took longer than a tick, the server makes up for the ticks that it has missed at once, so a pause of
     * a few ticks would be over before the client has sent or received anything.
     *
     * @param startedAt when the part of the snippet before the pause has started
     * @param ticks     how long it pauses
     * @return the {@link System#nanoTime} that the pause has to last until at least
     */
    long endOfPause(long startedAt, int ticks) {
        boolean isServerLate = calledAt - startedAt > TICK_NANOS;
        return isServerLate ? calledAt + Math.min(ticks, MAX_TICKS_TO_MAKE_UP) * TICK_NANOS : startedAt;
    }

    /**
     * Sends a message as the player, or runs it as a command if it starts with {@code /}.
     */
    public void chat(String message) {
        JsonObject params = new JsonObject();
        params.addProperty("message", message);
        messagesSince = call("chat.send", params).get("cursor").getAsLong();
    }

    /**
     * What the player has received since the last {@link #chat}, or since the snippet has started: the chat, the messages
     * of the server and the action bar, without colors.
     */
    public List<String> messages() {
        List<String> texts = new ArrayList<>();
        for (JsonElement message : readMessages("", MAX_MESSAGES).getAsJsonArray("messages")) {
            texts.add(message.getAsJsonObject().get("text").getAsString());
        }
        return texts;
    }

    /**
     * Whether one of the {@link #messages} contains the text.
     */
    public boolean hasMessage(String text) {
        return !readMessages(text, 1).getAsJsonArray("messages").isEmpty();
    }

    private JsonObject readMessages(String contains, int limit) {
        JsonObject params = new JsonObject();
        params.addProperty("since", messagesSince);
        params.addProperty("contains", contains);
        params.addProperty("limit", limit);
        return call("chat.read", params);
    }

    /**
     * Whether a screen is open, e.g. a menu.
     */
    public boolean hasScreen() {
        return gui().get("open").getAsBoolean();
    }

    /**
     * The open screen, like the tool {@code gui_read} returns it.
     */
    public JsonObject gui() {
        return call("gui.read", new JsonObject());
    }

    public void click(int slot) {
        clickSlot("click", slot);
    }

    public void rightClick(int slot) {
        clickSlot("right_click", slot);
    }

    public void shiftClick(int slot) {
        clickSlot("shift_click", slot);
    }

    public void drop(int slot) {
        clickSlot("drop", slot);
    }

    private void clickSlot(String action, int slot) {
        JsonObject params = new JsonObject();
        params.addProperty("slot", slot);
        act(action, params);
    }

    /**
     * @param hotbar 0-8, or 40 for the off hand
     */
    public void swap(int slot, int hotbar) {
        JsonObject params = new JsonObject();
        params.addProperty("slot", slot);
        params.addProperty("hotbar", hotbar);
        act("swap", params);
    }

    /**
     * @param widget its text, or its index in {@link #gui}
     */
    public void clickWidget(String widget) {
        JsonObject params = new JsonObject();
        params.addProperty("widget", widget);
        act("click_widget", params);
    }

    public void clickWidget(int index) {
        clickWidget(Integer.toString(index));
    }

    /**
     * Replaces the text of the first text field, or the lines of a sign.
     */
    public void type(String text) {
        JsonObject params = new JsonObject();
        params.addProperty("text", text);
        act("type", params);
    }

    public void type(String widget, String text) {
        JsonObject params = new JsonObject();
        params.addProperty("widget", widget);
        params.addProperty("text", text);
        act("type", params);
    }

    /**
     * Closes the open screen, or respawns on the death screen.
     */
    public void close() {
        act("close", new JsonObject());
    }

    private void act(String action, JsonObject params) {
        params.addProperty("action", action);
        params.addProperty("waits", false);
        call("gui.action", params);
    }

    /**
     * Presses the keys for a tick. They are named like in the tool {@code input}.
     */
    public void press(String... keys) {
        input("press", keys);
    }

    /**
     * Keeps the keys down until {@link #release}, e.g. {@code attack} to dig.
     */
    public void hold(String... keys) {
        input("hold", keys);
    }

    /**
     * Releases the keys, or all of them if there are none.
     */
    public void release(String... keys) {
        input("release", keys);
    }

    private void input(String mode, String... keys) {
        JsonArray names = new JsonArray();
        for (String key : keys) {
            names.add(key);
        }
        JsonObject params = new JsonObject();
        params.add("keys", names);
        input(mode, params);
    }

    private void input(String mode, JsonObject params) {
        params.addProperty("mode", mode);
        params.addProperty("waits", false);
        call("input", params);
    }

    public void look(double yaw, double pitch) {
        JsonObject params = new JsonObject();
        params.addProperty("yaw", yaw);
        params.addProperty("pitch", pitch);
        input("hold", params);
    }

    public void lookAt(double x, double y, double z) {
        JsonObject target = new JsonObject();
        target.addProperty("x", x);
        target.addProperty("y", y);
        target.addProperty("z", z);
        JsonObject params = new JsonObject();
        params.add("lookAt", target);
        input("hold", params);
    }

    public void lookAt(Location location) {
        lookAt(location.getX(), location.getY(), location.getZ());
    }

    /**
     * Selects a slot of the hotbar, 0-8.
     */
    public void hotbar(int slot) {
        JsonObject params = new JsonObject();
        params.addProperty("hotbar", slot);
        input("hold", params);
    }

    /**
     * The player as the client sees it, like the tool {@code player_state} returns it.
     */
    public JsonObject state() {
        return call("player.state", new JsonObject());
    }

    /**
     * @throws IllegalStateException if the client doesn't answer, or answers with an error
     */
    private JsonObject call(String method, JsonObject params) {
        try {
            return connection.call(method, params);
        } finally {
            calledAt = System.nanoTime();
        }
    }
}
