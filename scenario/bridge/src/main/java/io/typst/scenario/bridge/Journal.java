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

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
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
    // by the lanes
    private final Map<String, Integer> sizes = new HashMap<>();
    private final Map<String, Long> lastDroppedSeqs = new HashMap<>();

    public Journal(int capacity) {
        this.capacity = capacity;
    }

    /**
     * Adds {@code entry}, whose {@code seq} and {@code time} are set.
     */
    public synchronized void add(JsonObject entry) {
        add(entry, "");
    }

    /**
     * @param lane the entries of a lane are only pushed out by others of it, e.g. the chat not by the action bar
     */
    public synchronized void add(JsonObject entry, String lane) {
        entry.addProperty("lane", lane);
        entry.addProperty("seq", ++lastSeq);
        entry.addProperty("time", System.currentTimeMillis());
        entries.addLast(entry);
        if (sizes.merge(lane, 1, Integer::sum) > capacity) {
            JsonObject oldest = entries.stream().filter(it -> isIn(lane, it)).findFirst().orElseThrow();
            remove(oldest);
            lastDroppedSeqs.put(lane, oldest.get("seq").getAsLong());
        }
    }

    /**
     * Forgets {@code entry} if it's still remembered.
     */
    public synchronized void remove(JsonObject entry) {
        if (entries.removeIf(it -> it == entry)) {
            sizes.merge(entry.get("lane").getAsString(), -1, Integer::sum);
        }
    }

    private static boolean isIn(String lane, JsonObject entry) {
        return entry.get("lane").getAsString().equals(lane);
    }

    /**
     * The {@code since} to read only what is added from now on.
     */
    public synchronized long cursor() {
        return lastSeq;
    }

    /**
     * Reads only the entries of the lane, and {@code dropped} is only about them.
     *
     * @see #read
     */
    public synchronized JsonObject readLane(String lane, String name, long since, int limit) {
        JsonObject result = read(name, since, limit, entry -> isIn(lane, entry));
        result.remove("dropped");
        result.remove("droppedLanes");
        if (lastDroppedSeqs.getOrDefault(lane, since) > since) {
            result.addProperty("dropped", true);
        }
        return result;
    }

    /**
     * Reads the latest {@code limit} entries after {@code since} that match {@code filter}, oldest first.
     *
     * @return {@code {"cursor": ..., "<name>": [...], "omitted": <how many older ones are left out>,
     * "dropped": <whether entries after since, matching or not, are already forgotten>,
     * "droppedLanes": [<the other lanes with forgotten entries>]}}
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
        matched.forEach(entry -> {
            JsonObject copy = entry.deepCopy();
            copy.remove("lane");
            array.add(copy);
        });
        JsonObject result = new JsonObject();
        result.addProperty("cursor", lastSeq);
        result.add(name, array);
        if (omitted > 0) {
            result.addProperty("omitted", omitted);
        }
        JsonArray lanes = new JsonArray();
        lastDroppedSeqs.forEach((lane, seq) -> {
            if (seq > since && lane.isEmpty()) {
                result.addProperty("dropped", true);
            } else if (seq > since) {
                lanes.add(lane);
            }
        });
        if (!lanes.isEmpty()) {
            result.add("droppedLanes", lanes);
        }
        return result;
    }
}
