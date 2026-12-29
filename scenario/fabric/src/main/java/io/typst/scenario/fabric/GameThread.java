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

import io.typst.scenario.bridge.RpcException;
import net.minecraft.client.Minecraft;

import java.util.ArrayDeque;
import java.util.Queue;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.LockSupport;

/**
 * Runs code on the main thread of the client. The threads of the bridge wait for it, never the other way around.
 */
public final class GameThread {
    private static final int TIMEOUT_SECONDS = 10;

    private static final Queue<Runnable> AFTER_FRAME = new ArrayDeque<>();
    private static volatile CompletableFuture<Void> nextTick = new CompletableFuture<>();
    private static long lastFrame = System.nanoTime();

    private GameThread() {
    }

    static <T> T call(Callable<T> task) throws Exception {
        CompletableFuture<T> result = new CompletableFuture<>();
        Minecraft.getInstance().execute(() -> {
            if (result.isDone()) {
                return; // the caller has given up
            }
            try {
                result.complete(task.call());
            } catch (Throwable e) {
                result.completeExceptionally(e);
            }
        });
        try {
            return await(result);
        } finally {
            result.cancel(false);
        }
    }

    static <T> T await(CompletableFuture<T> future) throws Exception {
        try {
            return future.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            throw e.getCause() instanceof Exception cause ? cause : e;
        } catch (TimeoutException e) {
            throw new RpcException("The client didn't respond for " + TIMEOUT_SECONDS + " seconds");
        }
    }

    /**
     * Waits until the client has run {@code count} whole ticks since the last {@link #call}.
     */
    static void awaitTicks(int count) throws Exception {
        for (int i = 0; i < count; i++) {
            await(nextTick);
        }
    }

    /**
     * Runs {@code task} after the next frame is rendered. Has to be called on the main thread.
     */
    static void afterFrame(Runnable task) {
        AFTER_FRAME.add(task);
    }

    /**
     * Waits until a frame is drawn that has everything of the last {@link #call}.
     */
    static void awaitFrame() throws Exception {
        CompletableFuture<Void> frame = new CompletableFuture<>();
        call(() -> {
            afterFrame(() -> frame.complete(null));
            return null;
        });
        await(frame);
    }

    public static void onTickEnd() {
        // without input for a minute, the game draws only 30 or 10 frames a second, and a call waits for the next one
        Minecraft.getInstance().getFramerateLimitTracker().onInputReceived();
        CompletableFuture<Void> tick = nextTick;
        nextTick = new CompletableFuture<>();
        tick.complete(null);
    }

    /**
     * Handles what comes in the pause between two frames right away, instead of after it.
     *
     * @param handleAll handles the packets and the tasks that have come
     */
    public static void pause(int framesPerSecond, Runnable handleAll) {
        long nextFrame = lastFrame + TimeUnit.SECONDS.toNanos(1) / framesPerSecond;
        for (long now = System.nanoTime(); now - nextFrame < 0; now = System.nanoTime()) {
            // a packet or a task ends it
            LockSupport.parkNanos(nextFrame - now);
            handleAll.run();
        }
        lastFrame = System.nanoTime();
    }

    public static void onFrameEnd() {
        for (Runnable task = AFTER_FRAME.poll(); task != null; task = AFTER_FRAME.poll()) {
            task.run();
        }
    }
}
