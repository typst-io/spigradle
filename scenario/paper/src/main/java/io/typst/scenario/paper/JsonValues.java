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

package io.typst.scenario.paper;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import io.typst.scenario.bridge.RpcException;
import org.bukkit.Keyed;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.configuration.serialization.ConfigurationSerializable;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.util.*;

/**
 * Converts the values of the game to JSON.
 */
final class JsonValues {
    private static final int MAX_DEPTH = 6;
    private static final int MAX_ELEMENTS = 1000;
    private static final int MAX_STRING = 10_000;
    private static final int MAX_TO_STRING = 300;

    private final Set<Object> parents = Collections.newSetFromMap(new IdentityHashMap<>());
    // whether too much is an error instead of being left out
    private final boolean isWhole;
    private int elements;

    private JsonValues(boolean isWhole) {
        this.isWhole = isWhole;
    }

    /**
     * Shortens what is long, for values that nobody has asked for one by one, e.g. of an event.
     */
    static JsonElement of(Object value) {
        return new JsonValues(false).convert(value);
    }

    /**
     * What a snippet returns: a check of a shortened value could pass although what is left out is wrong.
     *
     * @throws RpcException if it's too long
     */
    static JsonElement ofReturned(Object value) throws RpcException {
        try {
            return new JsonValues(true).convert(value);
        } catch (TooLongException e) {
            throw new RpcException(e.getMessage());
        }
    }

    private static final class TooLongException extends RuntimeException {
        private TooLongException(String message) {
            super(message);
        }
    }

    private JsonElement convert(Object value) {
        if (value == null) {
            return JsonNull.INSTANCE;
        } else if (value instanceof JsonElement json) {
            // from the client
            return json;
        } else if (value instanceof Boolean bool) {
            return new JsonPrimitive(bool);
        } else if (value instanceof Number number) {
            try {
                return new JsonPrimitive(new BigDecimal(number.toString()));
            } catch (NumberFormatException e) {
                // NaN, or a class that writes it in its own way
                return new JsonPrimitive(number.toString());
            }
        } else if (value instanceof CharSequence text) {
            return new JsonPrimitive(shorten(text.toString(), MAX_STRING));
        } else if (value instanceof Enum<?> constant) {
            return new JsonPrimitive(constant.name());
        } else if (value instanceof World world) {
            return new JsonPrimitive(world.getName());
        } else if (value instanceof Player player) {
            return new JsonPrimitive(player.getName());
        } else if (value instanceof Entity entity) {
            return new JsonPrimitive(entity.getType().name() + "@" + position(entity.getLocation()));
        } else if (value instanceof Block block) {
            return new JsonPrimitive(block.getType() + "@" + block.getX() + "," + block.getY() + "," + block.getZ());
        } else if (value instanceof BlockState block) {
            return new JsonPrimitive(block.getType() + "@" + block.getX() + "," + block.getY() + "," + block.getZ());
        } else if (value instanceof Location location) {
            return new JsonPrimitive(describe(location));
        } else if (value instanceof ItemStack item) {
            return describe(item);
        } else if (value instanceof ConfigurationSerializable data) {
            // e.g. an ItemMeta, a PotionEffect or an AttributeModifier, which only has a key otherwise
            return convertContainer(data.serialize());
        } else if (value instanceof Keyed keyed) {
            return new JsonPrimitive(keyed.getKey().toString());
        } else if (value instanceof Map<?, ?> || value instanceof Collection<?> || value.getClass().isArray()) {
            return convertContainer(value);
        }
        String text = Adventure.plainText(value);
        if (text != null) {
            return new JsonPrimitive(shorten(text, MAX_STRING));
        }
        text = value.toString();
        // without the address, if it has no text of its own
        return new JsonPrimitive(text.equals(value.getClass().getName() + "@" + Integer.toHexString(value.hashCode()))
                ? value.getClass().getSimpleName() : shorten(text, isWhole ? MAX_STRING : MAX_TO_STRING));
    }

    private JsonElement convertContainer(Object value) {
        if (parents.size() >= MAX_DEPTH) {
            return new JsonPrimitive("(too deep)");
        }
        if (!parents.add(value)) {
            return new JsonPrimitive("(contains itself)");
        }
        try {
            if (value instanceof Map<?, ?> map) {
                JsonObject object = new JsonObject();
                int left = map.size();
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (isFull()) {
                        object.addProperty("...", left + " more");
                        break;
                    }
                    left--;
                    JsonElement key = convert(entry.getKey());
                    object.add(key.isJsonPrimitive() ? key.getAsString() : key.toString(), convert(entry.getValue()));
                }
                return object;
            }
            JsonArray array = new JsonArray();
            Collection<?> collection = value instanceof Collection<?> values ? values : arrayAsList(value);
            int left = collection.size();
            for (Object element : collection) {
                if (isFull()) {
                    array.add("... " + left + " more");
                    break;
                }
                left--;
                array.add(convert(element));
            }
            return array;
        } finally {
            parents.remove(value);
        }
    }

    /**
     * Like {@link Arrays#asList}, but for arrays of primitives such as {@code int[]} too.
     */
    private static Collection<?> arrayAsList(Object array) {
        return new AbstractList<>() {
            @Override
            public Object get(int index) {
                return Array.get(array, index);
            }

            @Override
            public int size() {
                return Array.getLength(array);
            }
        };
    }

    private static String position(Location at) {
        return String.format(Locale.ROOT, "%.2f,%.2f,%.2f", at.getX(), at.getY(), at.getZ());
    }

    private static String describe(Location location) {
        String world = location.isWorldLoaded() ? location.getWorld().getName() : "(no world)";
        String direction = location.getYaw() == 0 && location.getPitch() == 0 ? ""
                : String.format(Locale.ROOT, " yaw=%.1f pitch=%.1f", location.getYaw(), location.getPitch());
        return world + "@" + position(location) + direction;
    }

    /**
     * The same shape as the items that the client reports, and {@code meta} with what else the item has.
     */
    @SuppressWarnings("deprecation")
    private JsonObject describe(ItemStack item) {
        JsonObject object = new JsonObject();
        object.addProperty("id", item.getType().getKey().toString());
        object.addProperty("count", item.getAmount());
        ItemMeta meta = item.hasItemMeta() ? item.getItemMeta() : null;
        if (meta != null && meta.hasDisplayName()) {
            object.addProperty("name", meta.getDisplayName());
        }
        if (meta != null && meta.hasLore()) {
            JsonArray lore = new JsonArray();
            meta.getLore().forEach(lore::add);
            object.add("lore", lore);
        }
        if (meta != null) {
            Map<String, Object> rest = new LinkedHashMap<>(meta.serialize());
            // the texts are above, and are JSON in JSON here
            rest.keySet().removeAll(Set.of("meta-type", "display-name", "lore"));
            if (!rest.isEmpty()) {
                object.add("meta", convertContainer(rest));
            }
        }
        return object;
    }

    /**
     * Counts one more element.
     */
    private boolean isFull() {
        if (elements++ < MAX_ELEMENTS) {
            return false;
        }
        if (isWhole) {
            throw new TooLongException("The returned value has more than " + MAX_ELEMENTS + " elements. "
                    + "Return only what you need, e.g. its size or a part of it");
        }
        return true;
    }

    private String shorten(String text, int max) {
        if (text.length() <= max) {
            return text;
        }
        if (isWhole) {
            throw new TooLongException("The returned text has " + text.length() + " characters, more than " + max + ". "
                    + "Return only what you need, e.g. whether it contains something");
        }
        return text.substring(0, max) + "... (" + text.length() + " characters)";
    }

    /**
     * The text components of Paper, which the Spigot API doesn't have.
     */
    private static final class Adventure {
        private static final Class<?> COMPONENT;
        private static final Object SERIALIZER;

        static {
            Class<?> component = null;
            Object serializer = null;
            try {
                component = Class.forName("net.kyori.adventure.text.Component");
                serializer = Class.forName("net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer")
                        .getMethod("plainText").invoke(null);
            } catch (ReflectiveOperationException | LinkageError ignored) {
                // not Paper
            }
            COMPONENT = component;
            SERIALIZER = serializer;
        }

        static String plainText(Object value) {
            if (SERIALIZER == null || !COMPONENT.isInstance(value)) {
                return null;
            }
            try {
                return (String) Class.forName("net.kyori.adventure.text.serializer.ComponentSerializer")
                        .getMethod("serialize", COMPONENT).invoke(SERIALIZER, value);
            } catch (ReflectiveOperationException e) {
                return null;
            }
        }
    }
}
