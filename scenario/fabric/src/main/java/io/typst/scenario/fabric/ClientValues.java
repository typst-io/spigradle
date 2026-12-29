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
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import io.typst.scenario.bridge.RpcException;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.IntStream;

/**
 * Turns the values of the game into JSON, in the same shapes as the plugin does.
 */
final class ClientValues {
    private static final int MAX_DEPTH = 6;
    private static final int MAX_ELEMENTS = 1000;
    private static final int MAX_LENGTH = 10_000;

    private final Set<Object> parents = Collections.newSetFromMap(new IdentityHashMap<>());
    // whether too much is an error instead of being left out
    private final boolean isWhole;
    private int elements;

    private ClientValues(boolean isWhole) {
        this.isWhole = isWhole;
    }

    /**
     * Shortens what is long, for values that nobody has asked for one by one, e.g. of a packet.
     */
    static JsonElement of(Object value) {
        return new ClientValues(false).convert(value);
    }

    /**
     * What the code of a scenario returns: a check of a shortened value could pass although what is left out is wrong.
     *
     * @throws RpcException if it's too long
     */
    static JsonElement ofReturned(Object value) throws RpcException {
        try {
            return new ClientValues(true).convert(value);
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
        return switch (value) {
            case null -> JsonNull.INSTANCE;
            case JsonElement json -> json;
            case Boolean bool -> new JsonPrimitive(bool);
            case Number number -> convertNumber(number);
            case CharSequence text -> new JsonPrimitive(shorten(text.toString()));
            case Enum<?> constant -> new JsonPrimitive(constant.name());
            case Component text -> new JsonPrimitive(shorten(Texts.plain(text)));
            case ItemStack item -> item.isEmpty() ? JsonNull.INSTANCE : Texts.addItem(new JsonObject(), item);
            case Slot slot -> convert(slot.getItem());
            case Player player -> new JsonPrimitive(player.getGameProfile().name());
            case Entity entity -> new JsonPrimitive(entity.getType().toShortString() + "@" + entity.position());
            // a sound of a resource pack isn't registered
            case Holder<?> holder -> holder.unwrapKey().isPresent() ? new JsonPrimitive(holder.getRegisteredName())
                    : convert(holder.value());
            case SoundEvent sound -> new JsonPrimitive(sound.location().toString());
            case ParticleOptions particle -> new JsonPrimitive(
                    String.valueOf(BuiltInRegistries.PARTICLE_TYPE.getKey(particle.getType())));
            case Optional<?> optional -> convert(optional.orElse(null));
            case Map<?, ?> map -> convertMap(map);
            case Iterable<?> values when !(values instanceof java.nio.file.Path) -> convertAll(values, values);
            default -> value.getClass().isArray()
                    ? convertAll(value, IntStream.range(0, Array.getLength(value)).mapToObj(i -> Array.get(value, i)).toList())
                    : new JsonPrimitive(shorten(describe(value)));
        };
    }

    /**
     * Without the address, if it has no text of its own.
     */
    private static String describe(Object value) {
        String text = value.toString();
        return text.equals(value.getClass().getName() + "@" + Integer.toHexString(value.hashCode()))
                ? value.getClass().getSimpleName() : text;
    }

    private static JsonElement convertNumber(Number number) {
        try {
            return new JsonPrimitive(new BigDecimal(number.toString()));
        } catch (NumberFormatException e) {
            // NaN
            return new JsonPrimitive(number.toString());
        }
    }

    private JsonElement convertMap(Map<?, ?> map) {
        JsonObject object = new JsonObject();
        if (!enter(map)) {
            return new JsonPrimitive("(too deep)");
        }
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (isFull()) {
                object.addProperty("...", "more");
                break;
            }
            JsonElement key = convert(entry.getKey());
            object.add(key.isJsonPrimitive() ? key.getAsString() : key.toString(), convert(entry.getValue()));
        }
        parents.remove(map);
        return object;
    }

    /**
     * @param owner what the values are in
     */
    private JsonElement convertAll(Object owner, Iterable<?> values) {
        JsonArray array = new JsonArray();
        if (!enter(owner)) {
            return new JsonPrimitive("(too deep)");
        }
        for (Object value : values) {
            if (isFull()) {
                array.add("... more");
                break;
            }
            array.add(convert(value));
        }
        parents.remove(owner);
        return array;
    }

    private boolean enter(Object container) {
        return parents.size() < MAX_DEPTH && parents.add(container);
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

    private String shorten(String text) {
        if (text.length() <= MAX_LENGTH) {
            return text;
        }
        if (isWhole) {
            throw new TooLongException("The returned text has " + text.length() + " characters, more than " + MAX_LENGTH + ". "
                    + "Return only what you need, e.g. whether it contains something");
        }
        return text.substring(0, MAX_LENGTH) + "... (" + text.length() + " characters)";
    }
}
