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

import com.google.gson.JsonObject;
import io.typst.scenario.bridge.Journal;
import io.typst.scenario.bridge.Params;
import io.typst.scenario.bridge.RpcException;
import net.minecraft.network.protocol.BundlePacket;
import net.minecraft.network.protocol.Packet;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * Records the packets of the watched types, for what a player sees or hears that no event tells: particles, sounds, fake
 * entities...
 */
public final class Packets {
    private static final List<String> PACKAGES = List.of("game", "common", "ping", "cookie", "configuration", "login");
    private static final Set<String> IGNORED_GETTERS = Set.of("getClass", "type", "hashCode", "toString");
    private static final Journal JOURNAL = new Journal(1000);
    private static final Set<Class<?>> WATCHED = new CopyOnWriteArraySet<>();

    private Packets() {
    }

    /**
     * Called for both directions, on any thread.
     */
    public static void observe(Packet<?> packet) {
        if (WATCHED.isEmpty()) {
            return;
        }
        if (packet instanceof BundlePacket<?> bundle) {
            bundle.subPackets().forEach(Packets::observe);
            return;
        }
        for (Class<?> type : WATCHED) {
            if (type.isInstance(packet)) {
                JsonObject entry = new JsonObject();
                entry.addProperty("type", nameOf(packet.getClass()));
                entry.add("values", valuesOf(packet));
                JOURNAL.add(entry, nameOf(type));
            }
        }
    }

    /**
     * {@code ClientboundMoveEntityPacket.Pos} for a nested one.
     */
    private static String nameOf(Class<?> type) {
        return type.getName().substring(type.getPackageName().length() + 1).replace('$', '.');
    }

    private static JsonObject valuesOf(Packet<?> packet) {
        JsonObject values = new JsonObject();
        Arrays.stream(packet.getClass().getMethods())
                .filter(method -> method.getParameterCount() == 0 && method.getReturnType() != void.class
                        && !Modifier.isStatic(method.getModifiers()) && !method.isBridge()
                        && method.getDeclaringClass() != Object.class && !IGNORED_GETTERS.contains(method.getName()))
                .sorted(Comparator.comparing(Method::getName))
                .forEach(getter -> {
                    try {
                        getter.setAccessible(true);
                        values.add(getter.getName(), ClientValues.of(getter.invoke(packet)));
                    } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                        // it isn't available for this packet
                    }
                });
        return values;
    }

    private static Class<?> find(String name) throws RpcException {
        for (String part : PACKAGES) {
            try {
                Class<?> type = Class.forName("net.minecraft.network.protocol." + part + "." + name.replace('.', '$'),
                        false, Packet.class.getClassLoader());
                if (Packet.class.isAssignableFrom(type)) {
                    return type;
                }
            } catch (ClassNotFoundException | LinkageError ignored) {
                // it may be in the next one
            }
        }
        throw new RpcException("There is no packet " + name + " in this version of Minecraft");
    }

    static Object watch(Params params) throws RpcException {
        Class<?> type = find(params.getString("type"));
        JsonObject result = new JsonObject();
        result.addProperty("cursor", JOURNAL.cursor());
        WATCHED.add(type);
        return result;
    }

    static Object read(Params params) throws RpcException {
        return JOURNAL.readLane(nameOf(find(params.getString("type"))), "packets", params.getLong("since", 0),
                params.getInt("limit", 50));
    }

    static Object unwatch(Params params) throws RpcException {
        if (params.has("type")) {
            WATCHED.remove(find(params.getString("type")));
        } else {
            WATCHED.clear();
        }
        return Map.of();
    }
}
