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

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TextsTest {
    @Test
    void colorsAndFormats() {
        Component text = Component.literal("[")
                .append(Component.literal("Shop").withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD))
                .append("] ")
                .append(Component.literal("10").withStyle(style -> style.withColor(0x12AB34)))
                .append(Component.literal("$").withStyle(ChatFormatting.ITALIC));

        assertEquals("[§6§lShop§r] §#12ab3410§r§o$", Texts.formatted(text));
        assertEquals("[Shop] 10$", Texts.plain(text));
    }

    @Test
    void codesAreNotRepeated() {
        Component text = Component.literal("a").withStyle(ChatFormatting.RED).append("b").append("").append("c");

        assertEquals("§cabc", Texts.formatted(text));
    }

    @Test
    void codesInTheTextEndWithIt() {
        Component text = Component.empty().append("§cred").append("plain");

        assertEquals("§cred§rplain", Texts.formatted(text));
        assertEquals("redplain", Texts.plain(text));
    }

    @Test
    void colorCodes() {
        assertEquals("§0", Texts.colorCode(0));
        assertEquals("§f", Texts.colorCode(0xFFFFFF));
        assertEquals("§#0000ff", Texts.colorCode(0x0000FF));
    }
}
