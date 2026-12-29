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

import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;

import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

/**
 * The values that come from the games, and how they are compared.
 */
final class Values {
    // the one with x starts a color of the Spigot API, which has a code for each of its digits
    private static final Pattern COLOR = Pattern.compile("§[0-9a-fk-orxA-FK-ORX]");

    private Values() {
    }

    static Object ofJson(JsonElement json) {
        if (json == null || json.isJsonNull()) {
            return null;
        } else if (json.isJsonArray()) {
            List<Object> values = new ArrayList<>();
            json.getAsJsonArray().forEach(element -> values.add(ofJson(element)));
            return values;
        } else if (json.isJsonObject()) {
            Map<String, Object> values = new LinkedHashMap<>();
            json.getAsJsonObject().entrySet().forEach(entry -> values.put(withoutColors(entry.getKey()), ofJson(entry.getValue())));
            return values;
        }
        JsonPrimitive primitive = json.getAsJsonPrimitive();
        if (primitive.isBoolean()) {
            return primitive.getAsBoolean();
        }
        return primitive.isNumber() ? ofNumber(primitive.getAsString()) : withoutColors(primitive.getAsString());
    }

    /**
     * A text looks the same wherever it comes from. A screenshot shows its colors.
     */
    static String withoutColors(String text) {
        return COLOR.matcher(text).replaceAll("");
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> mapOf(Object value) {
        return value == null ? Map.of() : (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    static <T> List<T> listOf(Object value) {
        return value == null ? List.of() : (List<T>) value;
    }

    /**
     * An Integer, a Long or a Double, so that a scenario can cast it: {@code 20.0} is a Double in the game too.
     */
    private static Number ofNumber(String text) {
        if (!text.matches("-?\\d+")) {
            return Double.parseDouble(text);
        }
        BigInteger number = new BigInteger(text);
        if (number.bitLength() < Integer.SIZE) {
            return number.intValue();
        }
        return number.bitLength() < Long.SIZE ? (Number) number.longValue() : number;
    }

    /**
     * Numbers are equal if their values are, whatever their types are, also in lists and maps.
     */
    static boolean matches(Object actual, Object expected) {
        if (actual instanceof Boolean && expected instanceof String) {
            // it would always fail
            throw new IllegalArgumentException("The second argument is the expected value, not a description of the check: \""
                    + expected + '"');
        }
        if (expected instanceof String text && COLOR.matcher(text).find() && !text.equals(actual)) {
            throw new IllegalArgumentException("Texts never have colors here, so it can't be \"" + text + "\". Expect \""
                    + withoutColors(text) + "\", and look at the colors with screenshot()");
        }
        if (expected instanceof Set<?> b && actual instanceof Collection<?> a) {
            return a.size() == b.size() && b.stream().allMatch(it -> a.stream().anyMatch(value -> matches(value, it)));
        }
        Object simple = simplify(expected);
        if (simple != expected) {
            return matches(actual, simple);
        }
        if (actual instanceof Number a && expected instanceof Number b) {
            return isNumber(a) && isNumber(b) ? new BigDecimal(a.toString()).compareTo(new BigDecimal(b.toString())) == 0
                    : a.toString().equals(b.toString());
        }
        if (actual instanceof List<?> a && expected instanceof List<?> b) {
            return a.size() == b.size() && IntStream.range(0, a.size()).allMatch(i -> matches(a.get(i), b.get(i)));
        }
        if (actual instanceof Map<?, ?> a && expected instanceof Map<?, ?> b) {
            return a.keySet().equals(b.keySet()) && a.keySet().stream().allMatch(key -> matches(a.get(key), b.get(key)));
        }
        return Objects.equals(actual, expected);
    }

    /**
     * What a game would have made of the value: it only returns JSON.
     */
    private static Object simplify(Object expected) {
        return switch (expected) {
            case Character character -> character.toString();
            case Enum<?> constant -> constant.name();
            case Map<?, ?> map when !map.keySet().stream().allMatch(String.class::isInstance) -> {
                Map<String, Object> simple = new LinkedHashMap<>();
                map.forEach((key, value) -> simple.put(String.valueOf(key instanceof Enum<?> constant ? constant.name() : key), value));
                yield simple;
            }
            case null -> null;
            default -> expected.getClass().isArray()
                    ? IntStream.range(0, Array.getLength(expected)).mapToObj(i -> Array.get(expected, i)).toList() : expected;
        };
    }

    private static boolean isNumber(Number number) {
        return Double.isFinite(number.doubleValue());
    }

    static String describeMismatch(Object actual, Object expected) {
        return "expected " + describe(expected) + ", but was " + describe(actual);
    }

    /**
     * Texts have quotes, or {@code "3"} would look like {@code 3}.
     */
    static String describe(Object value) {
        return switch (value) {
            case CharSequence text -> '"' + text.toString() + '"';
            case List<?> values -> values.stream().map(Values::describe).toList().toString();
            case null, default -> String.valueOf(value);
        };
    }
}
