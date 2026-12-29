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

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.typst.scenario.bridge.Params;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChatTest {
    private static Params params(Object... values) {
        JsonObject json = new JsonObject();
        for (int i = 0; i < values.length; i += 2) {
            if (values[i + 1] instanceof Long number) {
                json.addProperty((String) values[i], number);
            } else {
                json.addProperty((String) values[i], (String) values[i + 1]);
            }
        }
        return new Params(json);
    }

    private static JsonArray read(long since) {
        return ((JsonObject) Chat.read(params("since", since))).getAsJsonArray("messages");
    }

    @Test
    void onlyTheMessagesOfTheScenarioAreFound() {
        Chat.record("system", Component.literal("[Accept] before"));
        long since = Chat.cursor();
        assertFalse(Chat.contains("[Accept]", since));
        Chat.record("system", Component.literal("[Acc").append(Component.literal("ept]").withStyle(ChatFormatting.GREEN)));
        assertTrue(Chat.contains("[Accept]", since));
        assertFalse(Chat.contains("[Deny]", since));
    }

    @Test
    void onlyTheActionBarIsShownAgainToKeepIt() {
        long since = Chat.cursor();
        Chat.record("title", Component.literal("Level up"));
        Chat.record("action_bar", Component.literal("Mana 5"));
        Chat.record("title", Component.literal("Level up"));
        Chat.record("action_bar", Component.literal("Mana 5"));
        assertEquals("[title Level up, title Level up, action_bar Mana 5]", read(since).asList().stream()
                .map(it -> it.getAsJsonObject().get("kind").getAsString() + " " + it.getAsJsonObject().get("text").getAsString())
                .toList().toString());
    }
}
