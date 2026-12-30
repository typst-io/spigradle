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

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerLevelChangeEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredListener;
import org.bukkit.scheduler.BukkitTask;

import java.lang.reflect.AccessibleObject;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Knows whether the next tick has something to do for what has just happened, e.g. a task that a plugin has scheduled. If
 * it hasn't, nobody has to wait for it. The ticks themselves stay as they are.
 *
 * <p>It reads the fields of the server, whose names can change with its version. What it can't find out counts as work, so
 * the only loss is the time until the end of the tick.
 */
final class TickWork {
    // the server only fires them in a tick, for what has happened before it
    private static final List<String> TICK_EVENTS = List.of(
            "com.destroystokyo.paper.event.server.ServerTickStartEvent",
            "com.destroystokyo.paper.event.server.ServerTickEndEvent",
            "com.destroystokyo.paper.event.player.PlayerArmorChangeEvent",
            "io.papermc.paper.event.entity.EntityEquipmentChangedEvent"
    );

    private static final Members MEMBERS = new Members();

    private final Plugin plugin;
    private final Listener ownListener;
    private final Object server;
    private final List<HandlerList> tickEvents = new ArrayList<>();

    /**
     * @param ownListener a listener of the plugin that does nothing for the others
     */
    TickWork(Plugin plugin, Listener ownListener) {
        this.plugin = plugin;
        this.ownListener = ownListener;
        Server bukkit = plugin.getServer();
        Object found = null;
        try {
            found = call(bukkit, "getServer");
            for (String name : TICK_EVENTS) {
                Class<? extends Event> type = findEvent(name);
                if (type != null) {
                    tickEvents.add(EventWatcher.handlersOf(type));
                }
            }
        } catch (Exception e) {
            // it isn't like the one of Paper
            found = null;
        }
        server = found;
    }

    private static Class<? extends Event> findEvent(String name) {
        try {
            return Class.forName(name).asSubclass(Event.class);
        } catch (ClassNotFoundException e) {
            // this version doesn't fire it
            return null;
        }
    }

    /**
     * The ids of the tasks that the plugins have scheduled. It can be called on any thread.
     */
    Set<Integer> tasks() {
        return Bukkit.getScheduler().getPendingTasks().stream().filter(task -> !task.getOwner().equals(plugin))
                .map(BukkitTask::getTaskId).collect(Collectors.toSet());
    }

    /**
     * Whether a plugin or a data pack does something in the next tick. Has to be called on the main thread.
     */
    boolean isLeftForPlugins() {
        if (server == null) {
            return true;
        }
        try {
            return hasListeners() || hasDueTask() || hasDueRegionTask() || !((Collection<?>) read(server, "processQueue")).isEmpty()
                    || hasTickFunctions() || hasNewCallback();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return true;
        }
    }

    /**
     * Sends the player what the tick would send: the changes of the menus, of the inventory and of the entities.
     *
     * @return whether there is more that only the next tick can send, or that it does in the world. Has to be called on the
     * main thread
     */
    boolean isLeftFor(Player player) {
        if (server == null) {
            return true;
        }
        try {
            Object handle = call(player, "getHandle");
            Object menu = read(handle, "containerMenu");
            Object inventory = read(handle, "inventoryMenu");
            call(menu, "broadcastChanges");
            if (menu != inventory) {
                call(inventory, "broadcastNonContainerSlotChanges");
            }
            if (hasUnsent(player, handle, menu) || hasChangedBlock()) {
                return true;
            }
            call(read(call(call(player.getWorld(), "getHandle"), "getChunkSource"), "chunkMap"), "tick");
            return false;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return true;
        }
    }

    private boolean hasListeners() {
        for (HandlerList handlers : tickEvents) {
            for (RegisteredListener listener : handlers.getRegisteredListeners()) {
                if (listener.getListener() != ownListener) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean hasDueTask() throws ReflectiveOperationException {
        Object scheduler = Bukkit.getScheduler();
        int nextTick = (int) read(scheduler, "currentTick") + 1;
        for (BukkitTask task : Bukkit.getScheduler().getPendingTasks()) {
            if (!task.getOwner().equals(plugin) && (long) call(task, "getNextRun") <= nextTick
                    // an old one of another thread, which goes on for long
                    && (task.isSync() || !Bukkit.getScheduler().isCurrentlyRunning(task.getTaskId()))) {
                return true;
            }
        }
        return false;
    }

    /**
     * The schedulers of Folia, which Paper has too.
     */
    private boolean hasDueRegionTask() throws ReflectiveOperationException {
        if (isDue(Bukkit.class.getMethod("getGlobalRegionScheduler").invoke(null), "tasksByDeadline")) {
            return true;
        }
        for (Object scheduler : (Object[]) call(read(server, "entitySchedulerTickList"), "getAllSchedulers")) {
            if (!((Collection<?>) read(scheduler, "currentlyExecuting")).isEmpty() || isDue(scheduler, "oneTimeDelayed")) {
                return true;
            }
        }
        return false;
    }

    private static boolean isDue(Object scheduler, String tasks) throws ReflectiveOperationException {
        synchronized (read(scheduler, "stateLock")) {
            return ((Map<?, ?>) read(scheduler, tasks)).containsKey((long) read(scheduler, "tickCount") + 1);
        }
    }

    private boolean hasTickFunctions() throws ReflectiveOperationException {
        Object functions = call(server, "getFunctions");
        return (boolean) read(functions, "postReload") || !((Collection<?>) read(functions, "ticking")).isEmpty();
    }

    /**
     * A button in the chat that runs code of a plugin only works after the next tick.
     */
    private static boolean hasNewCallback() throws ReflectiveOperationException {
        Class<?> provider = Class.forName("io.papermc.paper.adventure.providers.ClickCallbackProviderImpl",
                false, Bukkit.getServer().getClass().getClassLoader());
        for (String manager : List.of("ADVENTURE_CLICK_MANAGER", "DIALOG_CLICK_MANAGER")) {
            if (!((Collection<?>) read(provider.getField(manager).get(null), "queue")).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Sends the health and the experience, which the server only looks at in its ticks.
     */
    private static boolean hasUnsent(Player player, Object handle, Object menu) throws ReflectiveOperationException {
        Object food = call(handle, "getFoodData");
        boolean isHealthUnsent = (float) call(handle, "getHealth") != (float) read(handle, "lastSentHealth")
                || !call(food, "getFoodLevel").equals(read(handle, "lastSentFood"))
                || ((float) call(food, "getSaturationLevel") == 0) != (boolean) read(handle, "lastFoodSaturationZero");
        boolean isExperienceUnsent = !read(handle, "totalExperience").equals(read(handle, "lastSentExp"));
        boolean isLevelNew = !read(handle, "experienceLevel").equals(read(handle, "oldLevel"));
        if (!isValid(menu, handle) || player.getInventory().contains(Material.FILLED_MAP)
                || isLevelNew && PlayerLevelChangeEvent.getHandlerList().getRegisteredListeners().length > 0
                || (isHealthUnsent || isExperienceUnsent || isLevelNew) && hasScoreOfState(player)) {
            return true;
        }
        // like the tick, it remembers what it has sent: the value may change back before the next one
        if (isHealthUnsent) {
            player.sendHealthUpdate();
            write(handle, "lastSentHealth", call(handle, "getHealth"));
            write(handle, "lastSentFood", call(food, "getFoodLevel"));
            write(handle, "lastFoodSaturationZero", (float) call(food, "getSaturationLevel") == 0);
        }
        if (isExperienceUnsent) {
            player.sendExperienceChange(player.getExp(), player.getLevel());
            write(handle, "lastSentExp", read(handle, "totalExperience"));
        }
        return false;
    }

    /**
     * Whether a scoreboard shows the health, the level or something else that the tick writes into it.
     */
    private static boolean hasScoreOfState(Player player) {
        return Stream.of(Bukkit.getScoreboardManager().getMainScoreboard(), player.getScoreboard())
                .flatMap(scoreboard -> scoreboard.getObjectives().stream()).anyMatch(objective -> !objective.isModifiable());
    }

    private static boolean isValid(Object menu, Object handle) throws ReflectiveOperationException {
        for (Class<?> type = handle.getClass(); type != null; type = type.getSuperclass()) {
            if (type.getSimpleName().equals("Player")) {
                return (boolean) MEMBERS.method(menu.getClass(), "stillValid", type).invoke(menu, handle);
            }
        }
        throw new NoSuchMethodException("stillValid");
    }

    /**
     * What a changed block does to the ones around it comes in the next tick, like the packets that tell of it.
     */
    private boolean hasChangedBlock() throws ReflectiveOperationException {
        for (Object world : (Iterable<?>) call(server, "getAllLevels")) {
            if (!((Collection<?>) read(call(world, "getChunkSource"), "chunkHoldersToBroadcast")).isEmpty()
                    || !((Collection<?>) read(world, "blockEvents")).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private static Object read(Object owner, String field) throws ReflectiveOperationException {
        return MEMBERS.field(owner.getClass(), field).get(owner);
    }

    private static void write(Object owner, String field, Object value) throws ReflectiveOperationException {
        MEMBERS.field(owner.getClass(), field).set(owner, value);
    }

    private static Object call(Object owner, String method) throws ReflectiveOperationException {
        return MEMBERS.method(owner.getClass(), method).invoke(owner);
    }

    /**
     * Remembers the fields and the methods, also the ones that aren't public or that are inherited.
     */
    private static final class Members extends ClassValue<Map<String, AccessibleObject>> {
        @Override
        protected Map<String, AccessibleObject> computeValue(Class<?> type) {
            return new ConcurrentHashMap<>();
        }

        Field field(Class<?> owner, String name) throws NoSuchFieldException {
            Map<String, AccessibleObject> known = get(owner);
            if (known.get(name) instanceof Field field) {
                return field;
            }
            for (Class<?> type = owner; type != null; type = type.getSuperclass()) {
                try {
                    Field field = type.getDeclaredField(name);
                    field.setAccessible(true);
                    known.put(name, field);
                    return field;
                } catch (NoSuchFieldException ignored) {
                    // it may be inherited
                }
            }
            throw new NoSuchFieldException(owner.getName() + "." + name);
        }

        Method method(Class<?> owner, String name, Class<?>... parameters) throws NoSuchMethodException {
            Map<String, AccessibleObject> known = get(owner);
            if (known.get(name + "()") instanceof Method method) {
                return method;
            }
            for (Class<?> type = owner; type != null; type = type.getSuperclass()) {
                try {
                    Method method = type.getDeclaredMethod(name, parameters);
                    method.setAccessible(true);
                    known.put(name + "()", method);
                    return method;
                } catch (NoSuchMethodException ignored) {
                    // it may be inherited
                }
            }
            throw new NoSuchMethodException(owner.getName() + "." + name);
        }
    }
}
