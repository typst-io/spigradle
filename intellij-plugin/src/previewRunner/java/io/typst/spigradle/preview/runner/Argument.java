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

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A value the preview made up: a parameter, a constructor argument, a field of one of them or what a mock returned. */
final class Argument {
    /** Tokens name a value in {@code set} commands: a literal is written as {@code =literal}. */
    static final String NULL = "null";
    static final String MOCK = "mock";
    static final String REAL = "real";

    /** Where the value came from. */
    static final String SAMPLE = "sample";
    static final String DEFAULT = "default";
    static final String ADJUSTED = "adjusted";
    static final String EDITED = "edited";

    final String path;
    final String name;
    final String type;
    final Map<String, Argument> children = new LinkedHashMap<String, Argument>();
    String value = "";
    String source = SAMPLE;
    /** Tokens to choose from; free text is allowed too when {@link #text} is set. */
    List<String> choices = Collections.emptyList();
    boolean text;
    /** Tokens to try instead when the view rejects this value. */
    List<String> alternatives = Collections.emptyList();

    Argument(String path, String name, String type) {
        this.path = path;
        this.name = name;
        this.type = type;
    }

    Argument child(String path, String name, String type) {
        Argument child = new Argument(path, name, type);
        children.put(path, child);
        return child;
    }

    static String literal(String value) {
        return "=" + value;
    }

    /** The literal of a token, or null when it is not one. */
    static String literalOf(String token) {
        return token != null && token.startsWith("=") ? token.substring(1) : null;
    }

    static List<String> literals(List<String> values) {
        List<String> tokens = new ArrayList<String>();
        for (String value : values) tokens.add(literal(value));
        return tokens;
    }

    /** A token as the user reads it. */
    static String display(String token) {
        String literal = literalOf(token);
        return literal == null ? token : literal;
    }

    void collect(List<Argument> out) {
        out.add(this);
        for (Argument child : new ArrayList<Argument>(children.values())) child.collect(out);
    }

    Map<String, Object> toJson(int[] budget) {
        Map<String, Object> json = new LinkedHashMap<String, Object>();
        json.put("path", path);
        json.put("name", name);
        json.put("type", type);
        json.put("value", value);
        json.put("source", source);
        if (text) json.put("text", true);
        if (!choices.isEmpty()) json.put("choices", choices);
        List<Object> nested = new ArrayList<Object>();
        for (Argument child : children.values()) {
            if (budget[0]-- <= 0) break;
            nested.add(child.toJson(budget));
        }
        if (!nested.isEmpty()) json.put("children", nested);
        return json;
    }
}
