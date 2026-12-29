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

package io.typst.scenario.fabric;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemLore;

/**
 * Describes texts and items, without colors: a screenshot shows them.
 */
final class Texts {
    private Texts() {
    }

    static String plain(Component text) {
        return ChatFormatting.stripFormatting(text.getString());
    }

    /**
     * Adds the item to {@code json}, with the name and the lore as the player sees them.
     */
    static JsonObject addItem(JsonObject json, ItemStack item) {
        json.addProperty("id", BuiltInRegistries.ITEM.getKey(item.getItem()).toString());
        json.addProperty("count", item.getCount());
        Component name = item.getHoverName();
        if (!name.equals(item.getItem().getDefaultInstance().getHoverName())) {
            json.addProperty("name", plain(name));
        }
        ItemLore lore = item.get(DataComponents.LORE);
        if (lore != null && !lore.lines().isEmpty()) {
            JsonArray lines = new JsonArray();
            lore.lines().forEach(line -> lines.add(plain(line)));
            json.add("lore", lines);
        }
        return json;
    }
}
