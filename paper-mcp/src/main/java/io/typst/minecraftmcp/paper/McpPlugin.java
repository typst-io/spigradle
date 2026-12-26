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

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.typst.minecraftmcp.bridge.BridgeServer;
import io.typst.minecraftmcp.bridge.Params;
import io.typst.minecraftmcp.bridge.RpcException;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.event.Event;
import org.bukkit.event.server.ServerCommandEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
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
 * Answers the MCP server. See README.md of mcp-bridge for the methods.
 */
public final class McpPlugin extends JavaPlugin {
    // the MCP server waits a little longer
    private static final int TIMEOUT_MS = 30_000;
    private static final int CLEANUP_TICKS = 200;
    private static final int MAX_OUTPUT_MS = 300;
    private static final int QUIET_MS = 100;
    private static final int POLL_MS = 10;
    private static final Pattern MINECRAFT_VERSION = Pattern.compile("\\(MC: ([^)]+)\\)");

    private ServerClasses classes;
    private SnippetCompiler compiler;
    private EventWatcher events;
    // null if this server has none: its next tick runs the tasks then
    private Executor mainThread;
    private BridgeServer server;
    private volatile boolean isReady;

    @Override
    public void onEnable() {
        classes = new ServerClasses(Bukkit.class.getClassLoader(), () ->
                Arrays.stream(Bukkit.getPluginManager().getPlugins())
                        .filter(Plugin::isEnabled)
                        .flatMap(plugin -> ServerClasses.loadersOf(plugin).stream())
                        .toList());
        compiler = new SnippetCompiler(classes);
        events = new EventWatcher(this, classes);
        mainThread = findMainThread();
        getServer().getPluginManager().registerEvents(new KickGuard(), this);
        // in the working directory, like the logs
        Path discovery = Path.of(BridgeServer.FILE_NAME).toAbsolutePath();
        try {
            server = BridgeServer.start(discovery, Map.of(
                    "status", params -> status(),
                    "command.run", this::runCommand,
                    "java.execute", this::executeJava,
                    "events.watch", params -> {
                        Class<? extends Event> type = events.find(params.getString("type"));
                        return onMainThread(TIMEOUT_MS, () -> events.watch(type));
                    },
                    "events.unwatch", params ->
                            onMainThread(TIMEOUT_MS, () -> events.unwatch(params.getString("type", null))),
                    "events.read", params -> events.read(
                            params.getLong("since", 0), params.getString("type", null), params.getInt("limit", 50))
            ));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        getLogger().warning("Who can read " + discovery + " can run any code on this server. "
                + "Never use this plugin on a public server.");
        // the first tick comes after all the plugins are enabled
        getServer().getScheduler().runTask(this, () -> isReady = true);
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
        status.put("eventCursor", events.journal().cursor());
        return status;
    }

    private static double round(double value) {
        return Math.round(value * 100) / 100.0;
    }

    private Object runCommand(Params params) throws Exception {
        String command = params.getString("command").strip().replaceFirst("^/", "");
        try (LogCollector log = LogCollector.start(classes::describe)) {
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
                }
            });
            // Many plugins answer later, from another thread. This is a thread of the HTTP server, so the game goes on.
            if (params.has("collectMs")) {
                Thread.sleep(params.getInt("collectMs"));
            } else {
                awaitOutput(log);
            }
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("success", success);
            result.put("output", log.lines());
            return result;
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
        int timeoutMs = params.getInt("timeoutMs", 10_000);
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        if (!isReady) {
            // the classes of the plugins aren't available before
            onMainThread(timeoutMs, () -> null);
        }
        String code = params.getString("code");
        ClientConnection connection = new ClientConnection(
                params.has("clientDirectory") ? Path.of(params.getString("clientDirectory")) : null);
        SnippetClient client = new SnippetClient(connection);
        Execution execution = new Execution(new SnippetSteps(compiler.compile(code, client)), client);
        if (code.contains("client")) {
            client.skipOldMessages();
        }
        if (code.contains("wait")) {
            // it counts whole ticks
            getServer().getScheduler().runTask(this, execution);
        } else {
            runNow(execution);
        }
        try (connection) {
            JsonObject result = new JsonObject();
            result.add("value", execution.result.get(Math.max(1, end - System.nanoTime()), TimeUnit.NANOSECONDS));
            return result;
        } catch (TimeoutException e) {
            throw new RpcException(execution.stop(timeoutMs));
        } catch (ExecutionException e) {
            throw new RpcException(classes.describe(e.getCause()));
        }
    }

    /**
     * A snippet that runs on the main thread, and leaves it whenever it waits.
     */
    private final class Execution implements Runnable {
        private final SnippetSteps steps;
        private final SnippetClient client;
        private final CompletableFuture<JsonElement> result = new CompletableFuture<>();
        private long pausedUntil = System.nanoTime();
        private volatile boolean isStarted;
        private volatile boolean isRunning;

        private Execution(SnippetSteps steps, SnippetClient client) {
            this.steps = steps;
            this.client = client;
        }

        @Override
        public void run() {
            isStarted = true;
            if (result.isDone()) {
                return;
            }
            long now = System.nanoTime();
            if (now - pausedUntil < 0) {
                getServer().getScheduler().runTaskLater(McpPlugin.this, this, 1);
                return;
            }
            isRunning = true;
            try {
                int ticks = steps.run();
                pausedUntil = client.endOfPause(now, ticks);
                if (ticks == 0) {
                    result.complete(JsonValues.of(steps.value()));
                } else {
                    getServer().getScheduler().runTaskLater(McpPlugin.this, this, ticks);
                }
            } catch (Throwable e) {
                result.completeExceptionally(e);
            } finally {
                isRunning = false;
            }
        }

        /**
         * @return why it was stopped
         */
        private String stop(int timeoutMs) {
            result.cancel(false);
            getServer().getScheduler().runTask(McpPlugin.this, () -> cleanUp(true, CLEANUP_TICKS));
            if (!isStarted) {
                return "The main thread of the server was busy for " + timeoutMs + " ms, so it was not started";
            }
            return "It didn't finish in " + timeoutMs + " ms, "
                    + (isRunning ? "and still runs on the main thread" : "and was stopped at a wait(). Raise `timeoutMs` if it needs more");
        }

        /**
         * Runs what is in a {@code finally}, on the main thread, so not while the snippet still runs.
         */
        private void cleanUp(boolean isFirst, int ticksLeft) {
            try {
                int ticks = isFirst ? steps.stop() : steps.run();
                if (ticks > 0 && ticks <= ticksLeft) {
                    getServer().getScheduler().runTaskLater(McpPlugin.this, () -> cleanUp(false, ticksLeft - ticks), ticks);
                }
            } catch (Throwable e) {
                getLogger().log(Level.WARNING, "The finally of a stopped code has failed", e);
            }
        }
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
