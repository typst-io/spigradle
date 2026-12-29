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

package io.typst.scenario.bridge;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.StreamSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JournalTest {
    @Test
    void aLaneDoesNotPushOutTheOthers() {
        Journal journal = new Journal(2);
        long start = journal.cursor();
        JsonObject chat = new JsonObject();
        chat.addProperty("text", "chat");
        journal.add(chat);
        JsonObject last = null;
        for (int i = 0; i < 5; i++) {
            last = new JsonObject();
            last.addProperty("text", "bar " + i);
            journal.add(last, "action_bar");
        }
        JsonObject page = journal.read("messages", start, 10, entry -> true);
        assertEquals(List.of("chat", "bar 3", "bar 4"), page.getAsJsonArray("messages").asList().stream()
                .map(it -> it.getAsJsonObject().get("text").getAsString()).toList());
        assertFalse(page.has("dropped"));
        assertEquals("[\"action_bar\"]", page.get("droppedLanes").toString());
        assertFalse(page.getAsJsonArray("messages").get(0).getAsJsonObject().has("lane"));

        // a removed one makes room
        journal.remove(last);
        journal.add(new JsonObject(), "action_bar");
        assertEquals(3, journal.read("messages", start, 10, entry -> true).getAsJsonArray("messages").size());
    }

    private final Journal journal = new Journal(3);

    private void add(String name) {
        JsonObject entry = new JsonObject();
        entry.addProperty("name", name);
        journal.add(entry);
    }

    private static List<String> namesOf(JsonObject result) {
        return StreamSupport.stream(result.getAsJsonArray("entries").spliterator(), false)
                .map(entry -> entry.getAsJsonObject().get("name").getAsString())
                .toList();
    }

    @Test
    void readsWhatIsAddedAfterTheCursor() {
        add("a");
        long cursor = journal.cursor();
        assertEquals(List.of(), namesOf(journal.read("entries", cursor, 10, entry -> true)));
        add("b");
        JsonObject result = journal.read("entries", cursor, 10, entry -> true);
        assertEquals(List.of("b"), namesOf(result));
        assertEquals(journal.cursor(), result.get("cursor").getAsLong());
        assertFalse(result.has("omitted"));
    }

    @Test
    void tellsWhenEntriesAreForgotten() {
        add("a");
        long cursor = journal.cursor();
        List.of("b", "c", "d").forEach(this::add);
        assertFalse(journal.read("entries", cursor, 10, entry -> true).has("dropped"));
        add("e");
        assertTrue(journal.read("entries", cursor, 10, entry -> false).get("dropped").getAsBoolean());
        assertFalse(journal.read("entries", journal.cursor(), 10, entry -> true).has("dropped"));
    }

    @Test
    void aLaneOnlyTellsWhatItHasForgottenItself() {
        for (int i = 0; i < 5; i++) {
            journal.add(new JsonObject(), "often");
        }
        journal.add(new JsonObject(), "rare");
        assertTrue(journal.readLane("often", "entries", 0, 10).has("dropped"));
        JsonObject rare = journal.readLane("rare", "entries", 0, 10);
        assertFalse(rare.has("dropped") || rare.has("droppedLanes"));
        assertEquals(1, rare.getAsJsonArray("entries").size());
    }

    @Test
    void removesAnEntry() {
        add("a");
        JsonObject entry = new JsonObject();
        entry.addProperty("name", "b");
        journal.add(entry);
        journal.remove(entry);
        journal.remove(new JsonObject());
        assertEquals(List.of("a"), namesOf(journal.read("entries", 0, 10, it -> true)));
    }

    @Test
    void keepsTheLatestEntries() {
        List.of("a", "b", "c", "d").forEach(this::add);
        assertEquals(List.of("b", "c", "d"), namesOf(journal.read("entries", 0, 10, entry -> true)));
        JsonObject limited = journal.read("entries", 0, 1, entry -> !entry.get("name").getAsString().equals("d"));
        assertEquals(List.of("c"), namesOf(limited));
        assertEquals(1, limited.get("omitted").getAsInt());
    }
}
