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

import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * Answers the markers of the mod, which tell it that everything before them is done. See {@code Sync} in scenario-fabric.
 *
 * <p>A marker goes the way of what came before it: the commands wait in the queue of the main thread, and another thread
 * handles the chat. Then it's answered at once, unless there is something left for the next tick: see {@link TickWork}.
 */
final class SyncMarker {
    private static final String CHANNEL = "scenario:sync";

    private final Plugin plugin;
    // the server itself with its queue, or null if it isn't like the one of Paper
    private final Object server;
    private final Method wrap;
    private final Method schedule;
    private final Method countTasks;
    // to be answered at the end of the tick
    private final Queue<Player> waiting = new ConcurrentLinkedQueue<>();
    private final Listener tickListener = new Listener() {
    };
    private final TickWork work;
    private final OtherThreads threads = new OtherThreads();
    // at the end of the last tick, or at the last answer
    private OtherThreads.Moment lastMoment = threads.look();

    private SyncMarker(Plugin plugin) {
        this.plugin = plugin;
        Object found = null;
        Method wrapRunnable = null;
        Method scheduleTask = null;
        Method count = null;
        try {
            found = plugin.getServer().getClass().getMethod("getServer").invoke(plugin.getServer());
            for (Method method : found.getClass().getMethods()) {
                if (method.getName().equals("wrapRunnable") && !method.isBridge()) {
                    wrapRunnable = method;
                } else if (method.getName().equals("schedule") && method.getParameterCount() == 1) {
                    scheduleTask = method;
                } else if (method.getName().equals("getPendingTasksCount")) {
                    count = method;
                }
            }
        } catch (ReflectiveOperationException ignored) {
            // the scheduler has to do
        }
        server = wrapRunnable == null || scheduleTask == null || count == null ? null : found;
        wrap = wrapRunnable;
        schedule = scheduleTask;
        countTasks = count;
        work = new TickWork(plugin, tickListener);
    }

    /**
     * @return what it knows about the next tick
     */
    static TickWork register(Plugin plugin) {
        SyncMarker marker = new SyncMarker(plugin);
        plugin.getServer().getMessenger().registerOutgoingPluginChannel(plugin, CHANNEL);
        boolean isPaper = marker.registerTickEnd();
        plugin.getServer().getMessenger().registerIncomingPluginChannel(plugin, CHANNEL, (channel, player, message) -> {
            if (isPaper) {
                marker.afterCommands(() -> marker.settle(player));
            } else {
                // 1 is the same tick as 0, which hasn't sent its changes yet
                plugin.getServer().getScheduler().runTaskLater(plugin, () -> marker.answer(player), 2);
            }
        });
        return marker.work;
    }

    /**
     * Answers now if nothing is left to happen, or at the end of the next tick.
     */
    private void settle(Player player) {
        if (isChatting(player)) {
            return;
        }
        // what a plugin does in another thread often ends within the tick
        OtherThreads.Moment moment = threads.look();
        boolean haveWorked = OtherThreads.haveWorked(lastMoment, moment);
        // it sends the changes, which can fire an event, so it comes before the plugins
        if (haveWorked || work.isLeftFor(player) || work.isLeftForPlugins()) {
            waiting.add(player);
            return;
        }
        lastMoment = moment;
        answer(player);
    }

    /**
     * @return whether the server tells when a tick ends
     */
    private boolean registerTickEnd() {
        try {
            Class<? extends Event> type = Class.forName("com.destroystokyo.paper.event.server.ServerTickEndEvent")
                    .asSubclass(Event.class);
            plugin.getServer().getPluginManager().registerEvent(type, tickListener, EventPriority.MONITOR, (listener, event) -> {
                for (int left = waiting.size(); left > 0; left--) {
                    Player player = waiting.remove();
                    if (!isChatting(player)) {
                        answer(player);
                    }
                }
                if (!plugin.getServer().getOnlinePlayers().isEmpty()) {
                    lastMoment = threads.look();
                }
            }, plugin);
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    private void afterCommands(Runnable task) {
        if (server != null) {
            try {
                // a new task would wait for the next tick, since the packets are handled at the start of one
                if ((int) countTasks.invoke(server) > 0) {
                    schedule.invoke(server, wrap.invoke(server, task));
                    return;
                }
            } catch (ReflectiveOperationException ignored) {
                // it's run now
            }
        }
        task.run();
    }

    /**
     * Can be called on any thread.
     */
    private void onMainThread(Runnable task) {
        if (server != null) {
            try {
                schedule.invoke(server, wrap.invoke(server, task));
                return;
            } catch (ReflectiveOperationException ignored) {
                // the scheduler does it in the next tick
            }
        }
        plugin.getServer().getScheduler().runTask(plugin, task);
    }

    private void answer(Player player) {
        try {
            if (!player.getListeningPluginChannels().contains(CHANNEL)) {
                listen(player);
            }
            // on the main thread: Paper keeps what others send until the next tick
            player.sendPluginMessage(plugin, CHANNEL, new byte[0]);
        } catch (ReflectiveOperationException e) {
            plugin.getLogger().log(Level.WARNING, "This server can't answer the client", e);
        }
    }

    /**
     * Another thread handles the chat, for as long as the plugins take. The server keeps the messages of a player in a
     * chain, so if there still are some, the marker goes on from the end of it.
     */
    private boolean isChatting(Player player) {
        try {
            Object handle = player.getClass().getMethod("getHandle").invoke(player);
            Object connection = handle.getClass().getField("connection").get(handle);
            Object chain = read(connection, "chatMessageChain");
            if (((CompletableFuture<?>) read(chain, "head")).isDone()) {
                return false;
            }
            Consumer<Object> waitAgain = ignored -> onMainThread(() -> settle(player));
            chain.getClass().getMethod("append", CompletableFuture.class, Consumer.class)
                    .invoke(chain, CompletableFuture.completedFuture(null), waitAgain);
            return true;
        } catch (ReflectiveOperationException e) {
            // an older server, where the tick is enough most of the time
            return false;
        }
    }

    private static Object read(Object owner, String name) throws ReflectiveOperationException {
        Field field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }

    /**
     * Bukkit only sends to the channels that the client has registered, which the mod can't do without Fabric API.
     */
    @SuppressWarnings("unchecked")
    private static void listen(Player player) throws ReflectiveOperationException {
        Method add;
        try {
            add = player.getClass().getMethod("addChannel", String.class);
        } catch (NoSuchMethodException e) {
            // since Paper 1.21.7
            ((Set<String>) player.getClass().getMethod("channels").invoke(player)).add(CHANNEL);
            return;
        }
        add.invoke(player, CHANNEL);
    }
}
