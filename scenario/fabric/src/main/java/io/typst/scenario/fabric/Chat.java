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

package io.typst.scenario.fabric;

import com.google.gson.JsonObject;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.suggestion.Suggestion;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import io.typst.scenario.bridge.Journal;
import io.typst.scenario.bridge.Params;
import io.typst.scenario.bridge.RpcException;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.minecraft.util.StringUtil;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * Sends chat messages and commands, and records what the player receives.
 */
public final class Chat {
    private static final int MAX_MESSAGE_LENGTH = 256;
    private static final Journal MESSAGES = new Journal(2000);
    private static final Set<String> SHOWN_KINDS = Set.of("action_bar", "title", "subtitle");
    private static JsonObject lastActionBar = new JsonObject();
    private Chat() {
    }

    public static synchronized void record(String kind, Component message) {
        JsonObject json = new JsonObject();
        json.addProperty("kind", kind);
        json.addProperty("text", Texts.plain(message));
        if (SHOWN_KINDS.contains(kind)) {
            if (kind.equals("action_bar")) {
                // plugins send it again and again to keep it shown
                if (json.get("text").equals(lastActionBar.get("text"))) {
                    MESSAGES.remove(lastActionBar);
                }
                lastActionBar = json;
            }
            // it changes in every tick for some plugins, which would push out the chat
            MESSAGES.add(json, kind);
            return;
        }
        MESSAGES.add(json);
    }

    /**
     * What the tab key suggests after the text.
     */
    static Object complete(Params params) throws Exception {
        String text = params.getString("text");
        CompletableFuture<Suggestions> suggestions = GameThread.call(() -> {
            ClientPacketListener connection = ScenarioMod.player().connection;
            if (!text.startsWith("/")) {
                return SharedSuggestionProvider.suggest(connection.getSuggestionsProvider().getCustomTabSuggestions(),
                        new SuggestionsBuilder(text, text.lastIndexOf(' ') + 1));
            }
            StringReader command = new StringReader(text);
            command.skip();
            return connection.getCommands().getCompletionSuggestions(
                    connection.getCommands().parse(command, connection.getSuggestionsProvider()));
        });
        return Map.of("suggestions", GameThread.await(suggestions).getList().stream().map(Suggestion::getText).toList());
    }

    private static void requireAlive(LocalPlayer player) throws RpcException {
        if (player.isDeadOrDying()) {
            throw new RpcException("The player is dead, so the server ignores it. Respawn first");
        }
    }

    static long cursor() {
        return MESSAGES.cursor();
    }

    /**
     * Whether a message after {@code since} has the text.
     */
    static boolean contains(String text, long since) {
        return !MESSAGES.read("messages", since, 1, message -> message.get("text").getAsString().contains(text))
                .getAsJsonArray("messages").isEmpty();
    }

    static Object read(Params params) {
        return MESSAGES.read("messages", params.getLong("since", 0), params.getInt("limit", 50), message -> true);
    }

    static Object send(Params params) throws Exception {
        // the server would kick the player for the other characters
        String message = StringUtil.filterText(params.getString("message")).strip();
        if (message.isEmpty()) {
            throw new RpcException("The message is empty");
        }
        if (message.length() > MAX_MESSAGE_LENGTH) {
            throw new RpcException("The message is longer than " + MAX_MESSAGE_LENGTH + " characters");
        }
        return GameThread.call(() -> {
            requireAlive(ScenarioMod.player());
            Screen screen = Compat.screen();
            if (Screens.isQuestion(screen)) {
                // a menu that comes of the message would replace it, and nobody would know that it was there
                throw new RpcException(screen.getClass().getSimpleName() + " is open, so the player can't chat. "
                        + Screens.describeWayOut(screen));
            }
            ClientPacketListener connection = ScenarioMod.player().connection;
            long cursor = MESSAGES.cursor();
            if (message.startsWith("/")) {
                connection.sendCommand(message.substring(1));
            } else {
                connection.sendChat(message);
            }
            return Map.of("cursor", cursor);
        });
    }
}
