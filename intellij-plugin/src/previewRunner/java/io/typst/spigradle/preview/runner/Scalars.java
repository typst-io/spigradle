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

package io.typst.spigradle.preview.runner;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/** Values that are written as text: which ones to try for a parameter, and how to read them back. */
final class Scalars {
    /** Items that look different from each other, for lists of materials. */
    static final List<String> MATERIALS = Collections.unmodifiableList(Arrays.asList(
            "DIAMOND", "EMERALD", "GOLD_INGOT", "PAPER", "IRON_INGOT", "APPLE", "BOOK", "STONE", "ARROW"));

    private static final List<String> TIME_TYPES = Arrays.asList(
            "java.time.Instant", "java.time.LocalDateTime", "java.time.LocalDate", "java.time.LocalTime",
            "java.time.ZonedDateTime", "java.time.OffsetDateTime");

    /** Flags that would hide the view when they are off. */
    private static final Pattern POSITIVE_FLAG = Pattern.compile("(?i).*(enabled|available|online|valid|exists|loaded|ready|unlocked)$");
    private static final Pattern MATERIAL_NAME = Pattern.compile("(?i).*(material|icon|itemtype|itemid)$|item");
    private static final Pattern TIMESTAMP_NAME = Pattern.compile(".*(At|Time|Millis|Until|Timestamp)$|(?i)timestamp|millis|now");

    private Scalars() {
    }

    static boolean isScalar(Class<?> raw) {
        Class<?> type = Types.box(raw);
        return type == String.class || type == CharSequence.class || type == Boolean.class || type == Character.class
                || type == Integer.class || type == Long.class || type == Short.class || type == Byte.class
                || type == Double.class || type == Float.class || type == Number.class
                || type == UUID.class || type == BigDecimal.class || type == BigInteger.class
                || type.getName().equals("java.time.Duration") || TIME_TYPES.contains(type.getName());
    }

    /** Literals to try, best first. {@code index} is the position in a collection, so that elements differ. */
    static List<String> candidates(Class<?> raw, String name, int index) {
        Class<?> type = Types.box(raw);
        if (type == Boolean.class) {
            return POSITIVE_FLAG.matcher(name).matches() ? Arrays.asList("true", "false") : Arrays.asList("false", "true");
        }
        if (type == String.class || type == CharSequence.class) {
            String material = MATERIALS.get(index % MATERIALS.size());
            if (MATERIAL_NAME.matcher(name).matches()) return Arrays.asList(material, name, "");
            return Arrays.asList(index == 0 ? name : name + " " + (index + 1), String.valueOf(index + 1), material, "");
        }
        if (type == Character.class) return Collections.singletonList(String.valueOf((char) ('a' + index % 26)));
        if (type == UUID.class) return Collections.singletonList(new UUID(0L, index + 1L).toString());
        if (type.getName().equals("java.time.Duration")) return Arrays.asList("PT1M", "PT0S");
        if (TIME_TYPES.contains(type.getName())) return Collections.singletonList(now(type));
        if (type == Long.class && TIMESTAMP_NAME.matcher(name).matches()) {
            return Arrays.asList(String.valueOf(System.currentTimeMillis()), "0", "1");
        }
        if (type == Double.class || type == Float.class) return Arrays.asList("1.0", "0.0", "0.5", "10.0", "100.0");
        // One first: it is a valid page, amount, level and row count, where zero often is not. The larger ones are chest sizes.
        List<String> numbers = new ArrayList<String>();
        for (int n : new int[]{1, 0, 2, 3, 5, 6, 9, 18, 27, 36, 45, 54, 100, -1}) numbers.add(String.valueOf(n > 0 ? n + index : n));
        return numbers;
    }

    private static String now(Class<?> type) {
        try {
            return String.valueOf(type.getMethod("now").invoke(null));
        } catch (Exception e) {
            return "";
        }
    }

    /** Reads a literal; throws IllegalArgumentException when it does not fit the type. */
    static Object parse(Class<?> raw, String text) {
        Class<?> type = Types.box(raw);
        String trimmed = text.trim();
        try {
            if (type == String.class || type == CharSequence.class) return text;
            if (type == Boolean.class) {
                String lower = trimmed.toLowerCase(Locale.ROOT);
                if (!lower.equals("true") && !lower.equals("false")) throw new IllegalArgumentException();
                return Boolean.valueOf(lower);
            }
            if (type == Character.class) {
                if (text.length() != 1) throw new IllegalArgumentException();
                return text.charAt(0);
            }
            if (type == Integer.class || type == Number.class) return Integer.valueOf(trimmed);
            if (type == Long.class) return Long.valueOf(trimmed);
            if (type == Short.class) return Short.valueOf(trimmed);
            if (type == Byte.class) return Byte.valueOf(trimmed);
            if (type == Double.class) return Double.valueOf(trimmed);
            if (type == Float.class) return Float.valueOf(trimmed);
            if (type == UUID.class) return UUID.fromString(trimmed);
            if (type == BigDecimal.class) return new BigDecimal(trimmed);
            if (type == BigInteger.class) return new BigInteger(trimmed);
            Method parse = type.getMethod("parse", CharSequence.class);
            return parse.invoke(null, trimmed);
        } catch (IllegalArgumentException e) {
            throw invalid(raw, text);
        } catch (InvocationTargetException e) {
            throw invalid(raw, text);
        } catch (ReflectiveOperationException e) {
            throw invalid(raw, text);
        }
    }

    static IllegalArgumentException invalid(Class<?> type, String text) {
        return new IllegalArgumentException("\"" + text + "\" is not a valid " + Types.name(type));
    }
}
