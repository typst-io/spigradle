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
import io.typst.minecraftmcp.bridge.Params;
import io.typst.minecraftmcp.bridge.RpcException;

import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Runs the snippets on the main thread, and stops those that take too long or that the caller has cancelled.
 */
final class SnippetRunner {
    private static final int CLEANUP_TICKS = 200;
    private static final int MAX_CANCELLED = 100;
    private static final String CANCELLED = "Cancelled";

    interface Scheduler {
        /**
         * Runs the task on the main thread after the ticks, or in the next one if they are 0.
         */
        void runLater(Runnable task, int ticks);
    }

    private final ServerClasses classes;
    private final SnippetCompiler compiler;
    private final Scheduler scheduler;
    private final Executor mainThread;
    private final Logger logger;
    // by the ids that the caller has given them
    private final Map<String, Execution> executions = new HashMap<>();
    // the latest ids that were cancelled while they didn't run: a cancel can overtake its call
    private final Set<String> cancelled = Collections.newSetFromMap(new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
            return size() > MAX_CANCELLED;
        }
    });

    /**
     * @param mainThread runs a task on the main thread as soon as possible, so maybe between two ticks
     */
    SnippetRunner(ServerClasses classes, SnippetCompiler compiler, Scheduler scheduler, Executor mainThread, Logger logger) {
        this.classes = classes;
        this.compiler = compiler;
        this.scheduler = scheduler;
        this.mainThread = mainThread;
        this.logger = logger;
    }

    /**
     * Has to be called on another thread than the main thread, which it waits for.
     *
     * @param end the {@link System#nanoTime} when {@code timeoutMs} is over, some of which may have passed already
     */
    Object execute(Params params, int timeoutMs, long end) throws Exception {
        String id = params.getString("id", null);
        String code = params.getString("code");
        ClientConnection connection = new ClientConnection(
                params.has("clientDirectory") ? Path.of(params.getString("clientDirectory")) : null);
        SnippetClient client = new SnippetClient(connection);
        Execution execution = new Execution(new SnippetSteps(compiler.compile(code, client)), client);
        if (code.contains("client")) {
            client.skipOldMessages();
        }
        try (connection) {
            register(id, execution);
            if (code.contains("wait")) {
                // it counts whole ticks
                scheduler.runLater(execution, 0);
            } else {
                mainThread.execute(execution);
            }
            JsonObject result = new JsonObject();
            result.add("value", execution.result.get(Math.max(1, end - System.nanoTime()), TimeUnit.NANOSECONDS));
            return result;
        } catch (TimeoutException e) {
            execution.stop();
            throw new RpcException(execution.describeTimeout(timeoutMs));
        } catch (ExecutionException e) {
            throw e.getCause() instanceof RpcException stopped ? stopped
                    : new RpcException(classes.describe(e.getCause()));
        } finally {
            unregister(id);
        }
    }

    private synchronized void register(String id, Execution execution) throws RpcException {
        if (cancelled.remove(id)) {
            throw new RpcException(CANCELLED);
        }
        if (id != null) {
            executions.put(id, execution);
        }
    }

    private synchronized void unregister(String id) {
        executions.remove(id);
    }

    /**
     * Stops the snippet with the {@code id} at its {@code wait}, or doesn't let it start. It's no error if it has already
     * ended, which the caller can't know.
     */
    Object cancel(Params params) throws RpcException {
        String id = params.getString("id");
        Execution execution;
        synchronized (this) {
            execution = executions.get(id);
            if (execution == null) {
                cancelled.add(id);
            }
        }
        if (execution != null) {
            execution.stop();
        }
        return Map.of();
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
                scheduler.runLater(this, 1);
                return;
            }
            isRunning = true;
            try {
                int ticks = steps.run();
                pausedUntil = client.endOfPause(now, ticks);
                if (ticks == 0) {
                    result.complete(JsonValues.of(steps.value()));
                } else {
                    scheduler.runLater(this, ticks);
                }
            } catch (Throwable e) {
                result.completeExceptionally(e);
            } finally {
                isRunning = false;
            }
        }

        /**
         * Does nothing if it has ended or was already stopped: a second one would end the {@code finally} too.
         */
        private void stop() {
            if (result.completeExceptionally(new RpcException(CANCELLED))) {
                scheduler.runLater(() -> cleanUp(true, CLEANUP_TICKS), 0);
            }
        }

        private String describeTimeout(int timeoutMs) {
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
                    scheduler.runLater(() -> cleanUp(false, ticksLeft - ticks), ticks);
                }
            } catch (Throwable e) {
                logger.log(Level.WARNING, "The finally of a stopped code has failed", e);
            }
        }
    }
}
