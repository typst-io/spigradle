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

package io.typst.minecraftmcp.fabric;

import com.google.gson.JsonObject;
import io.typst.minecraftmcp.bridge.Journal;
import io.typst.minecraftmcp.bridge.Params;
import io.typst.minecraftmcp.bridge.RpcException;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.chat.Component;
import net.minecraft.util.StringUtil;

import java.util.Map;

/**
 * Sends chat messages and commands, and records what the player receives.
 */
public final class Chat {
    private static final int MAX_MESSAGE_LENGTH = 256;
    private static final Journal MESSAGES = new Journal(1000);
    private static JsonObject lastActionBar = new JsonObject();

    private Chat() {
    }

    public static synchronized void record(String kind, Component message) {
        JsonObject json = new JsonObject();
        json.addProperty("kind", kind);
        json.addProperty("text", Texts.plain(message));
        json.addProperty("formatted", Texts.formatted(message));
        if (kind.equals("action_bar")) {
            // plugins send it again and again to keep it shown, which would push out the chat
            if (json.get("formatted").equals(lastActionBar.get("formatted"))) {
                MESSAGES.remove(lastActionBar);
            }
            lastActionBar = json;
        }
        MESSAGES.add(json);
    }

    static long cursor() {
        return MESSAGES.cursor();
    }

    static Object read(Params params) {
        String contains = params.getString("contains", "");
        return MESSAGES.read("messages", params.getLong("since", 0), params.getInt("limit", 50),
                message -> message.get("text").getAsString().contains(contains));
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
            ClientPacketListener connection = McpClient.player().connection;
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
