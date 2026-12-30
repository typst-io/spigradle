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

import io.typst.scenario.bridge.BridgeServer;
import io.typst.scenario.bridge.Params;
import io.typst.scenario.bridge.RpcException;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.event.Event;
import org.bukkit.event.server.ServerCommandEvent;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Answers the SDK. See README.md of scenario-bridge for the methods.
 */
public final class ScenarioPlugin extends JavaPlugin {
    // the SDK waits a little longer
    private static final int TIMEOUT_MS = 30_000;
    private static final int MAX_OUTPUT_MS = 300;
    private static final int QUIET_MS = 100;
    private static final int POLL_MS = 10;
    private static final int MAX_TICK_MS = 1000;
    private static final int MAX_WAIT_MINUTES = 10;
    // the compiler is about as fast then as it gets
    private static final int WARM_UPS = 20;
    static final String TYPICAL_CODE = """
            var player = Bukkit.getPlayerExact("Player");
            player.getInventory().addItem(new ItemStack(Material.STONE, 3));
            wait(1);
            return player.getInventory().contains(Material.STONE) ? player.getLocation().toVector() : null;
            """;
    private static final Pattern MINECRAFT_VERSION = Pattern.compile("\\(MC: ([^)]+)\\)");

    private ServerClasses classes;
    private SnippetCompiler compiler;
    private SnippetRunner snippets;
    private EventWatcher events;
    private TickWork work;
    private final OtherThreads threads = new OtherThreads();
    // null if this server has none: its next tick runs the tasks then
    private Executor mainThread;
    private BridgeServer server;
    private volatile boolean isReady;
    // the compiler only does one thing at a time
    private volatile boolean isCodeSent;

    @Override
    public void onEnable() {
        classes = new ServerClasses(Bukkit.class.getClassLoader(), () ->
                Arrays.stream(Bukkit.getPluginManager().getPlugins())
                        .filter(Plugin::isEnabled)
                        .flatMap(plugin -> ServerClasses.loadersOf(plugin).stream())
                        .toList(), name -> {
            Plugin plugin = Bukkit.getPluginManager().getPlugin(name);
            return plugin == null || !plugin.isEnabled() ? List.of() : ServerClasses.loadersOf(plugin);
        });
        compiler = new SnippetCompiler(classes);
        events = new EventWatcher(this, classes);
        mainThread = findMainThread();
        snippets = new SnippetRunner(classes, compiler,
                (task, ticks) -> getServer().getScheduler().runTaskLater(this, task, ticks), this::runNow, getLogger());
        getServer().getPluginManager().registerEvents(new KickGuard(), this);
        work = SyncMarker.register(this);
        // in the working directory, like the logs
        Path discovery = Path.of(BridgeServer.FILE_NAME).toAbsolutePath();
        try {
            server = BridgeServer.start(discovery, Map.of(
                    "status", params -> status(),
                    "command.run", this::runCommand,
                    "java.execute", this::executeJava,
                    "java.cancel", snippets::cancel,
                    "events.watch", params -> {
                        Class<? extends Event> type = events.find(params.getString("type"));
                        return onMainThread(TIMEOUT_MS, () -> events.watch(type));
                    },
                    "events.unwatch", params -> {
                        if (!events.isWatching()) {
                            // every scenario starts with it, so it doesn't wait for the main thread
                            return Map.of();
                        }
                        Class<? extends Event> type = params.has("type") ? events.find(params.getString("type")) : null;
                        return onMainThread(TIMEOUT_MS, () -> {
                            events.unwatch(type);
                            return Map.of();
                        });
                    },
                    "events.read", params -> events.read(params.getString("type"), params.getLong("since", 0),
                            params.getInt("limit", 50)),
                    "ticks.wait", this::waitTicks
            ));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        getLogger().warning("Who can read " + discovery + " can run any code on this server. "
                + "Never use this plugin on a public server.");
        // the first tick comes after all the plugins are enabled
        getServer().getScheduler().runTask(this, () -> {
            isReady = true;
            String plugin = findTestedPlugin();
            Thread warmUp = new Thread(() -> warmUpCompiler(plugin), "scenario-warm-up");
            warmUp.setDaemon(true);
            warmUp.start();
        });
    }

    /**
     * The first code of a scenario would take a second otherwise, since Java has just started. Meanwhile, the player joins.
     *
     * @param plugin the one whose classes the scenarios prefer, or null
     */
    private void warmUpCompiler(String plugin) {
        try {
            for (int i = 0; i < WARM_UPS && !isCodeSent && isEnabled(); i++) {
                // it remembers the same code
                compiler.compile(TYPICAL_CODE + "// " + i, plugin);
            }
        } catch (RpcException | RuntimeException e) {
            // the server stops already, or a scenario will tell
            getLogger().log(Level.FINE, "Couldn't warm up the compiler", e);
        }
    }

    /**
     * It's only a guess, so the first code takes longer if it's wrong.
     *
     * @return null if there are several, or none
     */
    private String findTestedPlugin() {
        List<Plugin> others = Arrays.stream(getServer().getPluginManager().getPlugins())
                .filter(plugin -> plugin != this && plugin.isEnabled()).toList();
        return others.size() == 1 ? others.getFirst().getName() : null;
    }

    @Override
    public void onDisable() {
        if (server != null) {
            server.close();
            // Windows can't replace the jars of the plugins while they are open
            compiler.close();
        }
    }

    /**
     * The server itself, which runs a task as soon as it doesn't tick. The scheduler only does it in the next tick.
     */
    private static Executor findMainThread() {
        try {
            Object server = Bukkit.getServer().getClass().getMethod("getServer").invoke(Bukkit.getServer());
            return server instanceof Executor executor ? executor : null;
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    private void runNow(Runnable task) {
        // while the server starts, it runs tasks before the plugins are enabled
        if (isReady && mainThread != null) {
            mainThread.execute(task);
        } else {
            getServer().getScheduler().runTask(this, task);
        }
    }

    /**
     * It only reads what is safe on any thread, to answer while the server starts or hangs.
     */
    private Map<String, Object> status() {
        Matcher version = MINECRAFT_VERSION.matcher(Bukkit.getVersion());
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("ready", isReady);
        status.put("version", Bukkit.getName() + " " + Bukkit.getVersion());
        status.put("minecraftVersion", version.find() ? version.group(1) : Bukkit.getBukkitVersion());
        status.put("port", Bukkit.getPort());
        status.put("onlineMode", Bukkit.getOnlineMode());
        status.put("players", Bukkit.getOnlinePlayers().stream().map(player -> {
            Location at = player.getLocation();
            Map<String, Object> json = new LinkedHashMap<>();
            json.put("name", player.getName());
            json.put("world", player.getWorld().getName());
            json.put("x", round(at.getX()));
            json.put("y", round(at.getY()));
            json.put("z", round(at.getZ()));
            return json;
        }).toList());
        status.put("plugins", Arrays.stream(Bukkit.getPluginManager().getPlugins()).map(plugin -> {
            Map<String, Object> json = new LinkedHashMap<>();
            json.put("name", plugin.getName());
            json.put("version", plugin.getDescription().getVersion());
            json.put("enabled", plugin.isEnabled());
            return json;
        }).toList());
        return status;
    }

    private static double round(double value) {
        return Math.round(value * 100) / 100.0;
    }

    private Object runCommand(Params params) throws Exception {
        String command = params.getString("command").strip().replaceFirst("^/", "");
        try (LogCollector log = LogCollector.start(classes::describe)) {
            AtomicBoolean isTickNeeded = new AtomicBoolean();
            Set<Integer> tasks = work.tasks();
            OtherThreads.Moment moment = threads.look();
            boolean success = onMainThread(TIMEOUT_MS, () -> {
                try {
                    // dispatchCommand() doesn't fire it, but the console does, and plugins such as Skript listen to it
                    ServerCommandEvent event = new ServerCommandEvent(Bukkit.getConsoleSender(), command);
                    Bukkit.getPluginManager().callEvent(event);
                    if (event.isCancelled()) {
                        log.add("A plugin cancelled the ServerCommandEvent: it blocked the command or ran it by itself");
                        return false;
                    }
                    boolean exists = Bukkit.dispatchCommand(event.getSender(), event.getCommand());
                    if (!exists) {
                        log.add("There is no such command: " + event.getCommand());
                    }
                    return exists;
                } catch (RuntimeException e) {
                    log.add(classes.describe(e));
                    return false;
                } finally {
                    isTickNeeded.set(work.isLeftForPlugins());
                }
            });
            // this is a thread of the HTTP server, so the game goes on
            if (isTickNeeded.get()) {
                awaitTick();
            }
            // a thread that the command has woken up needs a moment to start
            Thread.sleep(1);
            if (!tasks.containsAll(work.tasks()) || OtherThreads.haveWorked(moment, threads.look())) {
                // many plugins answer later, from another thread
                awaitOutput(log);
            }
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("success", success);
            result.put("output", log.lines());
            return result;
        }
    }

    /**
     * Waits for the next tick, unless the server is stopping: then none comes.
     */
    private void awaitTick() throws InterruptedException, ExecutionException {
        CompletableFuture<Void> end = new CompletableFuture<>();
        try {
            getServer().getScheduler().runTaskLater(this, () -> end.complete(null), 1);
            end.get(MAX_TICK_MS, TimeUnit.MILLISECONDS);
        } catch (IllegalPluginAccessException | TimeoutException ignored) {
            // what has been logged until now is all that it can tell
        }
    }

    /**
     * Waits until there is output and no more comes, or until it's clear that there is none.
     */
    private static void awaitOutput(LogCollector log) throws InterruptedException {
        long start = System.nanoTime();
        long changedAt = start;
        int count = 0;
        for (long now = start; now - start < TimeUnit.MILLISECONDS.toNanos(MAX_OUTPUT_MS); now = System.nanoTime()) {
            int newCount = log.lines().size();
            if (newCount != count) {
                count = newCount;
                changedAt = now;
            } else if (count > 0 && now - changedAt >= TimeUnit.MILLISECONDS.toNanos(QUIET_MS)) {
                return;
            }
            Thread.sleep(POLL_MS);
        }
    }

    private Object executeJava(Params params) throws Exception {
        isCodeSent = true;
        int timeoutMs = params.getInt("timeoutMs", 10_000);
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        if (!isReady) {
            // the classes of the plugins aren't available before
            onMainThread(timeoutMs, () -> null);
        }
        return snippets.execute(params, timeoutMs, end);
    }

    private Object waitTicks(Params params) throws Exception {
        int ticks = params.getInt("ticks");
        if (ticks < 1) {
            throw new RpcException("ticks has to be positive");
        }
        CompletableFuture<Object> end = new CompletableFuture<>();
        getServer().getScheduler().runTaskLater(this, () -> end.complete(Map.of()), ticks);
        return end.get(MAX_WAIT_MINUTES, TimeUnit.MINUTES);
    }

    private <T> T onMainThread(int timeoutMs, Callable<T> task) throws Exception {
        AtomicBoolean isDecided = new AtomicBoolean();
        CompletableFuture<T> result = new CompletableFuture<>();
        runNow(() -> {
            if (!isDecided.compareAndSet(false, true)) {
                return;
            }
            try {
                result.complete(task.call());
            } catch (Throwable e) {
                result.completeExceptionally(e);
            }
        });
        try {
            return result.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new RpcException(isDecided.compareAndSet(false, true)
                    ? "The main thread of the server was busy for " + timeoutMs + " ms, so it was not started"
                    : "It didn't finish in " + timeoutMs + " ms, and still runs on the main thread");
        } catch (ExecutionException e) {
            throw e.getCause() instanceof RpcException expected ? expected
                    : new RpcException(classes.describe(e.getCause()));
        }
    }
}
