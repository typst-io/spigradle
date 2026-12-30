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

package io.typst.scenario.paper;

import io.typst.scenario.bridge.RpcException;
import org.bukkit.Keyed;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JsonValuesTest {
    private record Land(String name, int size) {
    }

    private static String json(Object value) {
        return JsonValues.of(value).toString();
    }

    @Test
    void plainValues() {
        assertEquals("null", json(null));
        assertEquals("true", json(true));
        assertEquals("[1,1.5,10000000000]", json(List.of(1, 1.5, 10_000_000_000L)));
        assertEquals("\"NaN\"", json(Double.NaN));
        assertEquals("\"a\\\"b\"", json("a\"b"));
        assertEquals("\"c\"", json('c'));
        assertEquals("\"Land[name=spawn, size=3]\"", json(new Land("spawn", 3)));
    }

    @Test
    void valuesOfTheGame() {
        assertEquals("\"STONE\"", json(Material.STONE));
        assertEquals("\"minecraft:sharpness\"", json((Keyed) () -> NamespacedKey.minecraft("sharpness")));
        assertEquals("\"(no world)@1.00,64.50,-3.25\"", json(new Location(null, 1, 64.5, -3.25)));
        assertEquals("\"(no world)@1.00,2.00,3.00 yaw=90.0 pitch=0.0\"", json(new Location(null, 1, 2, 3, 90, 0)));
    }

    @Test
    void serializableValuesHaveTheirFields() {
        assertEquals("{\"x\":1.0,\"y\":2.5,\"z\":3.0}", json(new Vector(1, 2.5, 3)));
    }

    @Test
    void containers() {
        Map<Object, Object> map = new LinkedHashMap<>();
        map.put(Material.DIRT, new int[]{1, 2});
        map.put(3, new String[]{"a", null});
        assertEquals("{\"DIRT\":[1,2],\"3\":[\"a\",null]}", json(map));
    }

    @Test
    void sizeIsLimited() {
        List<Object> cycle = new ArrayList<>();
        cycle.add(cycle);
        assertEquals("[\"(contains itself)\"]", json(cycle));

        Object nested = "deep";
        for (int i = 0; i < 10; i++) {
            nested = List.of(nested);
        }
        assertEquals("[[[[[[\"(too deep)\"]]]]]]", json(nested));

        assertTrue(json(Collections.nCopies(1500, 1)).endsWith(",1,\"... 500 more\"]"));
        assertTrue(json(Collections.nCopies(100, Collections.nCopies(100, 1))).length() < 10_000);
        assertTrue(json("a".repeat(20_000)).endsWith("a... (20000 characters)\""));
        assertTrue(json(new Land("a".repeat(400), 1)).endsWith("a... (419 characters)\""));
    }

    @Test
    void nothingOfAReturnedValueIsLeftOut() throws Exception {
        assertEquals(10_000, JsonValues.ofReturned("a".repeat(10_000)).getAsString().length());
        assertEquals(1000, JsonValues.ofReturned(Collections.nCopies(1000, 1)).getAsJsonArray().size());
        assertTrue(JsonValues.ofReturned(new Land("a".repeat(400), 1)).getAsString().endsWith("a, size=1]"));

        assertEquals("The returned text has 10001 characters, more than 10000. "
                + "Return only what you need, e.g. whether it contains something", errorOf(List.of("a".repeat(10_001))));
        String tooMany = "The returned value has more than 1000 elements. "
                + "Return only what you need, e.g. its size or a part of it";
        assertEquals(tooMany, errorOf(Collections.nCopies(1001, 1)));
        assertEquals(tooMany, errorOf(Collections.nCopies(100, Collections.nCopies(100, 1))));
    }

    private static String errorOf(Object value) {
        return assertThrows(RpcException.class, () -> JsonValues.ofReturned(value)).getMessage();
    }
}
