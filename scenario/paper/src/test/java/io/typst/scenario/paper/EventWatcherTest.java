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
import com.google.gson.JsonObject;
import io.typst.scenario.bridge.Journal;
import io.typst.scenario.bridge.RpcException;
import org.bukkit.plugin.RegisteredListener;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.EventExecutor;
import org.bukkit.event.Listener;
import java.util.stream.Collectors;
import java.lang.reflect.Proxy;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerJoinEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EventWatcherTest {
    public abstract static class LandEvent extends Event {
    }

    public static class ClaimEvent extends LandEvent implements Cancellable {
        private static final HandlerList HANDLERS = new HandlerList();
        private boolean cancelled;

        public static HandlerList getHandlerList() {
            return HANDLERS;
        }

        @Override
        public HandlerList getHandlers() {
            return HANDLERS;
        }

        @Override
        public boolean isCancelled() {
            return cancelled;
        }

        @Override
        public void setCancelled(boolean cancel) {
            cancelled = cancel;
        }

        public int getX() {
            return 3;
        }

        public String getOwner() {
            return null;
        }

        public boolean isFree() {
            return true;
        }

        public String getBroken() {
            throw new IllegalStateException();
        }

        public Object getEndless() {
            return new Object() {
                @Override
                public String toString() {
                    return "" + this;
                }
            };
        }

        public String message() {
            return "hi";
        }

        public boolean callEvent() {
            throw new AssertionError();
        }

        public String getNameOf(int id) {
            return "";
        }

        public String gettingStarted() {
            return "";
        }
    }

    public static class RadiusClaimEvent extends ClaimEvent {
    }

    public abstract static class BrokenEvent extends Event {
        public static HandlerList getHandlerList() {
            throw new IllegalStateException("not enabled yet");
        }
    }

    private final Journal journal = new Journal(10);

    /**
     * Fires the event with listeners that set {@code cancelled} at the priorities.
     */
    private void fire(Class<? extends Event> watched, ClaimEvent event, Map<EventPriority, Boolean> cancellers) {
        EventWatcher.Watch watch = new EventWatcher.Watch(watched, journal);
        for (EventPriority priority : EventPriority.values()) {
            if (cancellers.containsKey(priority)) {
                event.setCancelled(cancellers.get(priority));
            }
            watch.observe(priority, event);
        }
    }

    private JsonArray entries() {
        return journal.read("events", 0, 10, entry -> true).getAsJsonArray("events");
    }

    private JsonObject lastEntry() {
        return entries().get(entries().size() - 1).getAsJsonObject();
    }

    @Test
    void recordsTheEventOnce() {
        fire(ClaimEvent.class, new ClaimEvent(), Map.of());
        assertEquals(1, entries().size());
        assertEquals(ClaimEvent.class.getName(), lastEntry().get("type").getAsString());
        assertTrue(lastEntry().get("mainThread").getAsBoolean());
        assertEquals("{\"getOwner\":null,\"getX\":3,\"isFree\":true,\"message\":\"hi\"}", lastEntry().get("values").toString());
        assertFalse(lastEntry().get("cancelled").getAsBoolean());
        assertFalse(lastEntry().has("cancelledAt"));
    }

    @Test
    void recordsWhereItWasCancelled() {
        fire(ClaimEvent.class, new ClaimEvent(), Map.of(EventPriority.NORMAL, true));
        assertTrue(lastEntry().get("cancelled").getAsBoolean());
        assertEquals("NORMAL", lastEntry().get("cancelledAt").getAsString());

        fire(ClaimEvent.class, new ClaimEvent(), Map.of(EventPriority.LOWEST, true, EventPriority.HIGH, false));
        assertFalse(lastEntry().get("cancelled").getAsBoolean());
        assertFalse(lastEntry().has("cancelledAt"));

        fire(ClaimEvent.class, new ClaimEvent(),
                Map.of(EventPriority.LOWEST, true, EventPriority.NORMAL, false, EventPriority.HIGHEST, true));
        assertEquals("HIGHEST", lastEntry().get("cancelledAt").getAsString());
    }

    private static Plugin plugin(String name) {
        return (Plugin) Proxy.newProxyInstance(EventWatcherTest.class.getClassLoader(), new Class<?>[]{Plugin.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName", "toString" -> name;
                    case "isEnabled" -> true;
                    case "hashCode" -> name.hashCode();
                    case "equals" -> proxy == args[0];
                    default -> null;
                });
    }

    private static void register(Listener listener, EventPriority priority, String plugin, EventExecutor executor) {
        ClaimEvent.HANDLERS.register(new RegisteredListener(listener, executor, priority, plugin(plugin), false));
    }

    /**
     * Calls the listeners like Bukkit does.
     */
    private JsonObject fire(ClaimEvent event) throws Exception {
        for (RegisteredListener registered : ClaimEvent.HANDLERS.getRegisteredListeners()) {
            registered.callEvent(event);
        }
        return lastEntry();
    }

    @Test
    void tellsWhoHasCancelledIt() throws Exception {
        Listener none = new Listener() {
        };
        EventExecutor cancel = (listener, event) -> ((ClaimEvent) event).setCancelled(true);
        EventExecutor look = (listener, event) -> {
        };
        EventWatcher.Watch watch = new EventWatcher.Watch(ClaimEvent.class, journal);
        try {
            register(none, EventPriority.NORMAL, "Before", look);
            for (EventPriority priority : EventPriority.values()) {
                register(watch, priority, "Mcp", (listener, event) -> watch.observe(priority, event));
            }
            assertFalse(fire(new ClaimEvent()).has("cancelledBy"));
            // it's registered after the watch has started, so it runs behind it: only HIGH notices it
            register(none, EventPriority.NORMAL, "Lands", cancel);
            JsonObject entry = fire(new ClaimEvent());
            assertEquals("HIGH", entry.get("cancelledAt").getAsString());
            assertEquals("[\"Lands\"]", entry.get("cancelledBy").toString());
            register(none, EventPriority.LOW, "WorldGuard", cancel);
            register(none, EventPriority.NORMAL, "Late", look);
            assertEquals("[\"Before\",\"WorldGuard\"]", sorted(fire(new ClaimEvent())));
            // nobody could have done it
            ClaimEvent cancelled = new ClaimEvent();
            cancelled.setCancelled(true);
            assertEquals("[]", fire(cancelled).get("cancelledBy").toString());
        } finally {
            HandlerList.unregisterAll();
        }
    }

    private static String sorted(JsonObject entry) {
        return entry.getAsJsonArray("cancelledBy").asList().stream().map(Object::toString).sorted()
                .collect(Collectors.joining(",", "[", "]"));
    }

    @Test
    void ignoresTheOtherTypesOfTheHandlerList() {
        fire(RadiusClaimEvent.class, new ClaimEvent(), Map.of());
        assertEquals(0, entries().size());
        fire(ClaimEvent.class, new RadiusClaimEvent(), Map.of());
        assertEquals(1, entries().size());
    }

    @Test
    void findsTheHandlerList() throws RpcException {
        assertSame(ClaimEvent.HANDLERS, EventWatcher.handlersOf(RadiusClaimEvent.class));
        String error = assertThrows(RpcException.class, () -> EventWatcher.handlersOf(LandEvent.class)).getMessage();
        assertTrue(error.contains("has no static getHandlerList()"), error);
    }

    @Test
    void tellsWhyThePluginHasFailedToGiveTheHandlerList() {
        String error = assertThrows(RpcException.class, () -> EventWatcher.handlersOf(BrokenEvent.class)).getMessage();
        assertEquals("Failed to get the HandlerList of " + BrokenEvent.class.getName()
                + ": java.lang.IllegalStateException: not enabled yet", error);
    }

    @Test
    void findsEventsByTheirSimpleNameToo(@TempDir Path dir) throws Exception {
        String source = "public class %s extends org.bukkit.event.Event {"
                + " public org.bukkit.event.HandlerList getHandlers() { return null; } }";
        Path claim = Files.writeString(dir.resolve("LandClaimEvent.java"), "package land; " + source.formatted("LandClaimEvent"));
        Path same = Files.writeString(dir.resolve("BlockBreakEvent.java"), "package land; " + source.formatted("BlockBreakEvent"));
        Path other = Files.writeString(dir.resolve("NotAnEvent.java"), "package land; public class NotAnEvent {}");
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "-cp", System.getProperty("java.class.path"), "-d", dir.toString(), claim.toString(), same.toString(), other.toString()));
        Path jar = dir.resolve("land.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
            for (String name : List.of("LandClaimEvent", "BlockBreakEvent", "NotAnEvent")) {
                out.putNextEntry(new JarEntry("land/" + name + ".class"));
                Files.copy(dir.resolve("land/" + name + ".class"), out);
            }
        }
        ClassLoader server = getClass().getClassLoader();
        try (URLClassLoader plugin = new URLClassLoader(new URL[]{jar.toUri().toURL()}, server)) {
            EventWatcher watcher = new EventWatcher(null, new ServerClasses(server, () -> List.of(plugin)));
            assertSame(PlayerJoinEvent.class, watcher.find("PlayerJoinEvent"));
            assertSame(PlayerJoinEvent.class, watcher.find("org.bukkit.event.player.PlayerJoinEvent"));
            assertEquals("land.LandClaimEvent", watcher.find("LandClaimEvent").getName());
            assertEquals("Give the full name of the event, there are several: land.BlockBreakEvent, "
                    + "org.bukkit.event.block.BlockBreakEvent",
                    assertThrows(RpcException.class, () -> watcher.find("BlockBreakEvent")).getMessage());
            for (String name : List.of("NotAnEvent", "land.NotAnEvent", "NopeEvent", "land.NopeEvent")) {
                assertEquals("There is no event " + name,
                        assertThrows(RpcException.class, () -> watcher.find(name)).getMessage());
            }
        }
    }
}
