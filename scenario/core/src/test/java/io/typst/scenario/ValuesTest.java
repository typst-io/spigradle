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

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ValuesTest {
    private static Object of(String json) {
        return Values.ofJson(JsonParser.parseString(json));
    }

    @Test
    void valuesKeepTheirTypes() {
        assertEquals(3, of("3"));
        assertEquals(-2147483648, of("-2147483648"));
        assertEquals(2147483648L, of("2147483648"));
        assertEquals(20.0, of("20.0"));
        assertEquals("3", of("\"3\""));
        assertEquals(true, of("true"));
        assertNull(of("null"));
        assertEquals(Arrays.asList(1, null, Map.of("a", 2)), of("[1, null, {\"a\": 2}]"));
    }

    @Test
    void numbersAreComparedByTheirValues() {
        assertTrue(Values.matches(20.0, 20));
        assertTrue(Values.matches(3L, 3));
        assertTrue(Values.matches(List.of(1, 2.0), List.of(1.0, 2)));
        assertTrue(Values.matches(Map.of("a", 1), Map.of("a", 1.0)));
        assertTrue(Values.matches(Double.NaN, Double.NaN));
        assertFalse(Values.matches(3, 0));
        assertFalse(Values.matches(null, 0));
        assertFalse(Values.matches("3", 3));
        assertFalse(Values.matches(List.of(1), List.of(1, 2)));
    }

    @Test
    void textsHaveNoColors() {
        assertEquals(Map.of("name", List.of("Amber &aticket", "#ff")), of("{\"§lname\": [\"§eAmber &aticket\", \"§x§f§f§0§0§0§0#ff\"]}"));
        // it would never be equal
        assertThrows(IllegalArgumentException.class, () -> Values.matches("Amber", "§eAmber"));
    }

    private enum Color {
        RED
    }

    @Test
    void expectedValuesThatAGameCanNotReturn() {
        assertTrue(Values.matches(List.of(2, 1), Set.of(1, 2)));
        assertFalse(Values.matches(List.of(1, 1), Set.of(1, 2)));
        assertFalse(Values.matches(List.of(1, 2, 3), Set.of(1, 2)));
        assertTrue(Values.matches(List.of(1, 2), new int[]{1, 2}));
        assertFalse(Values.matches(List.of(1, 2), new int[]{2, 1}));
        assertTrue(Values.matches("a", 'a'));
        assertTrue(Values.matches("RED", Color.RED));
        assertTrue(Values.matches(Map.of("1", "x"), Map.of(1, "x")));
        assertTrue(Values.matches(Map.of("RED", List.of(1)), Map.of(Color.RED, new int[]{1})));
    }

    @Test
    void aDescriptionIsNotAnExpectedValue() {
        assertThrows(IllegalArgumentException.class, () -> Values.matches(true, "the stock is 0"));
    }

    @Test
    void textsAreQuoted() {
        assertEquals("expected 3, but was \"3\"", Values.describeMismatch("3", 3));
        assertEquals("expected 0, but was null", Values.describeMismatch(null, 0));
        assertEquals("expected [\"a\", 1], but was []", Values.describeMismatch(List.of(), List.of("a", 1)));
    }
}
