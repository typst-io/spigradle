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

package io.typst.minecraftmcp.fabric;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemLore;

import java.util.Optional;

/**
 * Describes texts and items.
 */
final class Texts {
    private static final int[] LEGACY_COLORS = {
            0x000000, 0x0000AA, 0x00AA00, 0x00AAAA, 0xAA0000, 0xAA00AA, 0xFFAA00, 0xAAAAAA,
            0x555555, 0x5555FF, 0x55FF55, 0x55FFFF, 0xFF5555, 0xFF55FF, 0xFFFF55, 0xFFFFFF
    };

    private Texts() {
    }

    static String plain(Component text) {
        return ChatFormatting.stripFormatting(text.getString());
    }

    /**
     * The text with its colors and formats as {@code §} codes.
     */
    static String formatted(Component text) {
        return formatted(text, Style.EMPTY);
    }

    private static String formatted(Component text, Style base) {
        StringBuilder result = new StringBuilder();
        String[] last = {""};
        text.visit((style, part) -> {
            String codes = codes(style);
            if (!part.isEmpty() && !codes.equals(last[0])) {
                // a color also resets the formats before it
                if (style.getColor() == null && !result.isEmpty()) {
                    result.append("§r");
                }
                result.append(codes);
            }
            if (!part.isEmpty()) {
                result.append(part);
                // codes in the text itself change the style too
                last[0] = part.indexOf('§') < 0 ? codes : null;
            }
            return Optional.empty();
        }, base);
        return result.toString();
    }

    private static String codes(Style style) {
        return (style.getColor() == null ? "" : colorCode(style.getColor().getValue()))
                + (style.isObfuscated() ? "§k" : "")
                + (style.isBold() ? "§l" : "")
                + (style.isStrikethrough() ? "§m" : "")
                + (style.isUnderlined() ? "§n" : "")
                + (style.isItalic() ? "§o" : "");
    }

    static String colorCode(int rgb) {
        for (int i = 0; i < LEGACY_COLORS.length; i++) {
            if (LEGACY_COLORS[i] == rgb) {
                return "§" + Integer.toHexString(i);
            }
        }
        return "§#%06x".formatted(rgb);
    }

    /**
     * Adds the item to {@code json}, with the name and the lore as the player sees them.
     */
    static JsonObject addItem(JsonObject json, ItemStack item) {
        json.addProperty("id", BuiltInRegistries.ITEM.getKey(item.getItem()).toString());
        json.addProperty("count", item.getCount());
        Component name = item.getHoverName();
        if (!name.equals(item.getItem().getDefaultInstance().getHoverName())) {
            // the game shows a custom name in italics unless it says otherwise
            boolean custom = item.has(DataComponents.CUSTOM_NAME);
            json.addProperty("name", formatted(name, custom ? Style.EMPTY.withItalic(true) : Style.EMPTY));
        }
        ItemLore lore = item.get(DataComponents.LORE);
        if (lore != null && !lore.lines().isEmpty()) {
            JsonArray lines = new JsonArray();
            lore.styledLines().forEach(line -> lines.add(formatted(line)));
            json.add("lore", lines);
        }
        return json;
    }
}
