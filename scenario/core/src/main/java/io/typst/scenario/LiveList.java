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

import com.google.gson.JsonObject;

import java.util.AbstractList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * A list that has what was recorded until it's read. A loop over it, a stream and {@code toString} read it once.
 */
final class LiveList<T> extends AbstractList<T> {
    // as many as the games remember of a type
    private static final int MAX_RECORDS = 1000;

    private final Supplier<List<T>> reader;

    LiveList(Supplier<List<T>> reader) {
        this.reader = reader;
    }

    /**
     * @param name    {@code events} or {@code packets}
     * @param watched the answer when the watching has started
     */
    static <T> LiveList<T> of(Game game, String name, String type, JsonObject watched, Function<Map<String, Object>, T> record) {
        JsonObject params = new JsonObject();
        params.addProperty("type", type);
        params.addProperty("since", watched.get("cursor").getAsLong());
        params.addProperty("limit", MAX_RECORDS);
        return new LiveList<>(() -> {
            JsonObject page = game.call(name + ".read", params);
            if (page.has("dropped")) {
                throw new ScenarioException("More than " + MAX_RECORDS + " " + name + " of the type " + type
                        + " came, so the first ones are lost");
            }
            return page.getAsJsonArray(name).asList().stream().map(it -> record.apply(Values.mapOf(Values.ofJson(it)))).toList();
        });
    }

    @Override
    public T get(int index) {
        return reader.get().get(index);
    }

    @Override
    public int size() {
        return reader.get().size();
    }

    @Override
    public Iterator<T> iterator() {
        return reader.get().iterator();
    }

    @Override
    public Stream<T> stream() {
        return reader.get().stream();
    }

    @Override
    public boolean contains(Object value) {
        return reader.get().contains(value);
    }
}
