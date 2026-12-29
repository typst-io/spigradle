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
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * What the player has open when it's read.
 *
 * @param isOpen  the others are null or empty if it isn't
 * @param type    the class in the game, e.g. {@code ContainerScreen} for a chest or a menu of a plugin
 * @param slots   the ones with an item, also of the inventory of the player
 * @param carried the item that the mouse carries, or null
 */
public record Screen(boolean isOpen, String type, String title, List<Item> slots, List<Widget> widgets, Item carried) {
    public Screen {
        slots = new Slots(slots);
        widgets = List.copyOf(widgets);
    }

    /**
     * The item in the slot, or null if it's empty.
     */
    public Item slot(int number) {
        return slots.stream().filter(item -> item.slot() == number).findFirst().orElse(null);
    }

    @Override
    public String toString() {
        if (!isOpen) {
            return "closed";
        }
        List<String> parts = new ArrayList<>(List.of(type + " \"" + title + '"'));
        if (!slots.isEmpty()) {
            parts.add("slots " + slots);
        }
        if (!widgets.isEmpty()) {
            parts.add("widgets " + widgets);
        }
        if (carried != null) {
            parts.add("carried " + carried);
        }
        return String.join(", ", parts);
    }

    /**
     * Tells the slots of the player from the ones of the menu.
     */
    private static final class Slots extends AbstractList<Item> {
        private final List<Item> items;

        Slots(List<Item> items) {
            this.items = List.copyOf(items);
        }

        @Override
        public Item get(int index) {
            return items.get(index);
        }

        @Override
        public int size() {
            return items.size();
        }

        @Override
        public String toString() {
            return items.stream().map(item -> (item.inventory() ? "own " : "") + item).collect(Collectors.joining(", ", "[", "]"));
        }
    }
}
