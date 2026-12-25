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

package io.typst.minecraftmcp.paper;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.typst.minecraftmcp.bridge.Journal;
import io.typst.minecraftmcp.bridge.RpcException;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredListener;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Records the events of the watched types.
 */
final class EventWatcher {
    private static final int CAPACITY = 1000;
    // the last three are already in the other fields
    private static final Set<String> IGNORED_GETTERS =
            Set.of("getHandlers", "getClass", "getEventName", "isAsynchronous", "isCancelled");

    private final Plugin plugin;
    private final ServerClasses classes;
    private final Journal journal = new Journal(CAPACITY);
    private final Map<Class<?>, Watch> watches = new LinkedHashMap<>();

    EventWatcher(Plugin plugin, ServerClasses classes) {
        this.plugin = plugin;
        this.classes = classes;
    }

    Journal journal() {
        return journal;
    }

    /**
     * Has to be called on the main thread, like {@link #unwatch}.
     */
    JsonObject watch(Class<? extends Event> type) throws RpcException {
        HandlerList handlers = handlersOf(type);
        // watching it again puts it behind the listeners that were registered since then
        Watch watch = new Watch(type, journal);
        Watch previous = watches.put(type, watch);
        if (previous != null) {
            handlers.unregister(previous);
        }
        JsonArray listeners = new JsonArray();
        for (RegisteredListener registered : handlers.getRegisteredListeners()) {
            if (registered.getListener() instanceof Watch) {
                continue;
            }
            JsonObject listener = new JsonObject();
            listener.addProperty("plugin", registered.getPlugin().getName());
            listener.addProperty("priority", registered.getPriority().name());
            listener.addProperty("ignoreCancelled", registered.isIgnoringCancelled());
            listener.addProperty("listener", registered.getListener().getClass().getName());
            listeners.add(listener);
        }
        long cursor = journal.cursor();
        for (EventPriority priority : EventPriority.values()) {
            plugin.getServer().getPluginManager().registerEvent(
                    type, watch, priority, (listener, event) -> watch.observe(priority, event), plugin, false);
        }
        JsonObject result = new JsonObject();
        result.addProperty("type", type.getName());
        result.addProperty("cursor", cursor);
        result.add("listeners", listeners);
        return result;
    }

    /**
     * @param name the type to stop watching, or null for all
     */
    JsonObject unwatch(String name) {
        watches.values().removeIf(watch -> {
            boolean matches = name == null || isNamed(watch.type.getName(), name);
            if (matches) {
                HandlerList.unregisterAll(watch);
            }
            return matches;
        });
        JsonArray watching = new JsonArray();
        watches.keySet().stream().map(Class::getName).distinct().forEach(watching::add);
        JsonObject result = new JsonObject();
        result.add("watching", watching);
        return result;
    }

    /**
     * @param name the type to read, or null for all
     */
    JsonObject read(long since, String name, int limit) {
        return journal.read("events", since, limit,
                entry -> name == null || isNamed(entry.get("type").getAsString(), name));
    }

    static boolean isNamed(String fullName, String name) {
        return fullName.equals(name) || fullName.endsWith("." + name) || fullName.endsWith("$" + name);
    }

    /**
     * Finds an event of the server or of a plugin. See {@link ServerClasses#namesOf} for simple names.
     *
     * @param name the full or the simple name
     */
    Class<? extends Event> find(String name) throws RpcException {
        List<Class<? extends Event>> events = new ArrayList<>();
        for (String candidate : name.contains(".") ? Set.of(name) : classes.namesOf(name)) {
            try {
                Class<?> type = classes.find(candidate);
                if (Event.class.isAssignableFrom(type)) {
                    events.add(type.asSubclass(Event.class));
                }
            } catch (ClassNotFoundException | LinkageError ignored) {
                // another one may be available
            }
        }
        if (events.isEmpty()) {
            throw new RpcException("There is no event " + name);
        }
        if (events.size() > 1) {
            throw new RpcException("Give the full name of the event, there are several: "
                    + events.stream().map(Class::getName).collect(Collectors.joining(", ")));
        }
        return events.get(0);
    }

    static HandlerList handlersOf(Class<? extends Event> type) throws RpcException {
        for (Class<?> current = type; current != null && current != Event.class; current = current.getSuperclass()) {
            try {
                Method method = current.getDeclaredMethod("getHandlerList");
                method.setAccessible(true);
                return (HandlerList) method.invoke(null);
            } catch (NoSuchMethodException ignored) {
                // it may use the one of its parent
            } catch (ReflectiveOperationException | RuntimeException e) {
                throw new RpcException("Failed to get the HandlerList of " + type.getName() + ": " + e);
            }
        }
        throw new RpcException(type.getName() + " has no static getHandlerList(), so nothing can listen to it. "
                + "Watch its subclasses instead.");
    }

    /**
     * Records the events of a type. An event may come on any thread.
     */
    static final class Watch implements Listener {
        private final Class<? extends Event> type;
        private final Journal journal;
        private final Map<Event, EventPriority> cancelledAt = Collections.synchronizedMap(new IdentityHashMap<>());

        Watch(Class<? extends Event> type, Journal journal) {
            this.type = type;
            this.journal = journal;
        }

        /**
         * Called at every priority, after the other listeners of the priority.
         */
        void observe(EventPriority priority, Event event) {
            // the types that share a HandlerList come too
            if (!type.isInstance(event)) {
                return;
            }
            if (event instanceof Cancellable cancellable && cancellable.isCancelled()) {
                cancelledAt.putIfAbsent(event, priority);
            } else {
                cancelledAt.remove(event);
            }
            if (priority != EventPriority.MONITOR) {
                return;
            }
            EventPriority cancelledBy = cancelledAt.remove(event);
            JsonObject entry = new JsonObject();
            entry.addProperty("type", type.getName());
            if (event instanceof Cancellable) {
                entry.addProperty("cancelled", cancelledBy != null);
            }
            if (cancelledBy != null) {
                entry.addProperty("cancelledAt", cancelledBy.name());
            }
            // Bukkit makes sure that they are the same
            entry.addProperty("mainThread", !event.isAsynchronous());
            entry.add("values", valuesOf(event));
            journal.add(entry);
        }

        private static JsonObject valuesOf(Event event) {
            JsonObject values = new JsonObject();
            Arrays.stream(event.getClass().getMethods())
                    .filter(Watch::isGetter)
                    .sorted(Comparator.comparing(Method::getName))
                    .forEach(getter -> {
                        try {
                            getter.setAccessible(true);
                            values.add(getter.getName(), JsonValues.of(getter.invoke(event)));
                        } catch (ReflectiveOperationException | RuntimeException | StackOverflowError
                                 | LinkageError ignored) {
                            // it isn't available for this event, or has a broken toString()
                        }
                    });
            return values;
        }

        private static boolean isGetter(Method method) {
            return method.getName().matches("(get|is|use|should|will)[A-Z].*|message|originalMessage|blockList")
                    && method.getParameterCount() == 0
                    && method.getReturnType() != void.class
                    && !Modifier.isStatic(method.getModifiers())
                    && !method.isBridge()
                    && !IGNORED_GETTERS.contains(method.getName());
        }
    }
}
