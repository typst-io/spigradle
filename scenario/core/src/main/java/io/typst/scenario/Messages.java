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

import java.util.AbstractList;
import java.util.List;

/**
 * A list of messages that finds a text in them. {@code contains("error")} of other lists is only true if a whole message
 * is {@code error}, so {@code !messages().contains("error")} would pass although an error came.
 */
final class Messages extends AbstractList<String> {
    private final List<String> texts;

    Messages(List<String> texts) {
        this.texts = List.copyOf(texts);
    }

    @Override
    public String get(int index) {
        return texts.get(index);
    }

    @Override
    public int size() {
        return texts.size();
    }

    @Override
    public boolean contains(Object text) {
        return texts.stream().anyMatch(message -> message.contains(String.valueOf(text)));
    }
}
