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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Turns a Bukkit ItemStack into the plain data the IDE draws. */
final class ItemDescriber {
    private static final String COMPONENT = "net.kyori.adventure.text.Component";
    private static Object legacySerializer;
    private static boolean serializerResolved;

    private ItemDescriber() {
    }

    static Map<String, Object> describe(ClassLoader loader, Object item) {
        if (item == null) return null;
        Object type = Reflect.call(item, "getType");
        if (type == null) return null;
        String typeName = String.valueOf(Reflect.call(type, "name") != null ? Reflect.call(type, "name") : type);
        if (typeName.endsWith("AIR")) return null;

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("key", key(type, typeName));
        out.put("material", typeName);
        Object amount = Reflect.call(item, "getAmount");
        out.put("amount", amount instanceof Number ? ((Number) amount).intValue() : 1);

        Object meta = Reflect.call(item, "getItemMeta");
        if (meta != null) {
            String name = null;
            if (Boolean.TRUE.equals(Reflect.call(meta, "hasDisplayName"))) {
                Object component = Reflect.call(meta, "displayName");
                name = component != null ? text(loader, component) : stringOrNull(Reflect.call(meta, "getDisplayName"));
            }
            if (name == null && Boolean.TRUE.equals(Reflect.call(meta, "hasItemName"))) {
                Object component = Reflect.call(meta, "itemName");
                name = component != null ? text(loader, component) : stringOrNull(Reflect.call(meta, "getItemName"));
            }
            if (name != null) out.put("name", name);

            List<String> lore = new ArrayList<String>();
            Object components = Reflect.call(meta, "lore");
            if (components instanceof List) {
                for (Object line : (List<?>) components) lore.add(text(loader, line));
            } else {
                Object legacy = Reflect.call(meta, "getLore");
                if (legacy instanceof List) {
                    for (Object line : (List<?>) legacy) lore.add(String.valueOf(line));
                }
            }
            if (!lore.isEmpty()) out.put("lore", lore);

            boolean glint = Boolean.TRUE.equals(Reflect.call(meta, "hasEnchants"));
            if (Boolean.TRUE.equals(Reflect.call(meta, "hasEnchantmentGlintOverride"))) {
                glint = Boolean.TRUE.equals(Reflect.call(meta, "getEnchantmentGlintOverride"));
            }
            out.put("glint", glint);

            if (Boolean.TRUE.equals(Reflect.call(meta, "isHideTooltip"))) out.put("hideTooltip", true);
            if (Boolean.TRUE.equals(Reflect.call(meta, "hasCustomModelData"))) {
                Object cmd = Reflect.call(meta, "getCustomModelData");
                if (cmd instanceof Number) out.put("customModelData", ((Number) cmd).intValue());
            }

            Object color = Reflect.call(meta, "getColor");
            if (color != null) {
                Object rgb = Reflect.call(color, "asRGB");
                if (rgb instanceof Number) out.put("color", ((Number) rgb).intValue());
            }

            Object damage = Reflect.call(meta, "getDamage");
            if (damage instanceof Number && ((Number) damage).intValue() > 0) {
                int max = 0;
                if (Boolean.TRUE.equals(Reflect.call(meta, "hasMaxDamage"))) {
                    Object value = Reflect.call(meta, "getMaxDamage");
                    if (value instanceof Number) max = ((Number) value).intValue();
                }
                if (max <= 0) {
                    Object value = Reflect.call(type, "getMaxDurability");
                    if (value instanceof Number) max = ((Number) value).intValue();
                }
                if (max > 0) {
                    out.put("durability", Math.max(0.0, 1.0 - ((Number) damage).doubleValue() / max));
                }
            }
        } else {
            out.put("glint", false);
        }
        return out;
    }

    private static String key(Object type, String typeName) {
        Object key = Reflect.call(type, "getKey");
        if (key == null) key = Reflect.call(type, "key");
        if (key != null) {
            String text = key.toString();
            Object asString = Reflect.call(key, "asString");
            if (asString instanceof String) text = (String) asString;
            if (text.indexOf(':') > 0) return text;
        }
        return "minecraft:" + typeName.toLowerCase(Locale.ROOT);
    }

    /** Legacy `§` text of a String or an Adventure Component, keeping hex colors as `§x§r§r§g§g§b§b`. */
    static String text(ClassLoader loader, Object value) {
        if (value == null) return "";
        if (value instanceof String) return (String) value;
        if (Reflect.isA(value, COMPONENT)) {
            Object serializer = legacySerializer(loader);
            if (serializer != null) {
                Object text = Reflect.call(serializer, "serialize", value);
                if (text instanceof String) return (String) text;
            }
        }
        return String.valueOf(value);
    }

    private static synchronized Object legacySerializer(ClassLoader loader) {
        if (serializerResolved) return legacySerializer;
        serializerResolved = true;
        Class<?> type = Reflect.load(loader, "net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer");
        if (type == null) return null;
        try {
            Object builder = Reflect.callStatic(type, "builder");
            builder = Reflect.invoke(builder, "character", '§');
            builder = Reflect.invoke(builder, "hexColors");
            builder = Reflect.invoke(builder, "useUnusualXRepeatedCharacterHexFormat");
            legacySerializer = Reflect.invoke(builder, "build");
        } catch (Throwable t) {
            try {
                legacySerializer = Reflect.callStatic(type, "legacySection");
            } catch (Throwable ignored) {
                legacySerializer = null;
            }
        }
        return legacySerializer;
    }

    private static String stringOrNull(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
