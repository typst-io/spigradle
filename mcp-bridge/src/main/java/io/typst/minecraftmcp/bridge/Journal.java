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

package io.typst.minecraftmcp.bridge;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.ArrayDeque;
import java.util.function.Predicate;

/**
 * Remembers the latest entries, e.g. events or chat messages, so that the ones after a point can be read.
 * It can be used by any thread.
 */
public final class Journal {
    private final int capacity;
    private final ArrayDeque<JsonObject> entries = new ArrayDeque<>();
    // a cursor of the previous run of the game has to be older than the entries of this run, however many it had
    private long lastSeq = System.currentTimeMillis() * 1000;
    private long lastDroppedSeq;

    public Journal(int capacity) {
        this.capacity = capacity;
    }

    /**
     * Adds {@code entry}, whose {@code seq} and {@code time} are set.
     */
    public synchronized void add(JsonObject entry) {
        entry.addProperty("seq", ++lastSeq);
        entry.addProperty("time", System.currentTimeMillis());
        entries.addLast(entry);
        if (entries.size() > capacity) {
            lastDroppedSeq = entries.removeFirst().get("seq").getAsLong();
        }
    }

    /**
     * Forgets {@code entry} if it's still remembered.
     */
    public synchronized void remove(JsonObject entry) {
        entries.removeLastOccurrence(entry);
    }

    /**
     * The {@code since} to read only what is added from now on.
     */
    public synchronized long cursor() {
        return lastSeq;
    }

    /**
     * Reads the latest {@code limit} entries after {@code since} that match {@code filter}, oldest first.
     *
     * @return {@code {"cursor": ..., "<name>": [...], "omitted": <how many older ones are left out>,
     * "dropped": <whether entries after since, matching or not, are already forgotten>}}
     */
    public synchronized JsonObject read(String name, long since, int limit, Predicate<JsonObject> filter) {
        ArrayDeque<JsonObject> matched = new ArrayDeque<>();
        int omitted = 0;
        for (JsonObject entry : entries) {
            if (entry.get("seq").getAsLong() <= since || !filter.test(entry)) {
                continue;
            }
            matched.addLast(entry);
            if (matched.size() > limit) {
                matched.removeFirst();
                omitted++;
            }
        }
        JsonArray array = new JsonArray();
        matched.forEach(entry -> array.add(entry.deepCopy()));
        JsonObject result = new JsonObject();
        result.addProperty("cursor", lastSeq);
        result.add(name, array);
        if (omitted > 0) {
            result.addProperty("omitted", omitted);
        }
        if (lastDroppedSeq > since) {
            result.addProperty("dropped", true);
        }
        return result;
    }
}
