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

import java.util.List;

/**
 * An item.
 *
 * @param slot      its number in the open menu, or in the inventory of the player: 0-8 are the hotbar, 36-39 the boots to
 *                  the helmet and 40 the off hand. -1 for the one that the mouse carries
 * @param name      null if it has its normal name
 * @param inventory whether the slot belongs to the inventory of the player, not to the menu
 */
public record Item(int slot, String id, int count, String name, List<String> lore, boolean inventory) {
    /**
     * Without what is empty, since an AI reads it: {@code 0: stone x64}
     */
    @Override
    public String toString() {
        return (slot < 0 ? "" : slot + ": ") + id.replaceFirst("^minecraft:", "") + (count == 1 ? "" : " x" + count)
                + (name == null ? "" : " \"" + name + '"') + (lore.isEmpty() ? "" : " " + lore);
    }
}
