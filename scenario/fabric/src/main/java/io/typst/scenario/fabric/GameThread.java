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

import io.typst.scenario.bridge.Params;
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

    /**
     * Whether nobody sees the window. Some frames are still drawn, since they load the terrain.
     */
    public static final boolean IS_HIDDEN = Boolean.getBoolean("scenario.hidden");
    private static final long HIDDEN_FRAME_NANOS = TimeUnit.MILLISECONDS.toNanos(50);
    // a call would have to wait for the end of a frame, so the next one waits while the calls keep coming, but not for longer
    private static final long MAX_FRAME_DELAY_NANOS = TimeUnit.MILLISECONDS.toNanos(250);
    private static final long CALL_GAP_NANOS = TimeUnit.MILLISECONDS.toNanos(5);
    // the next tick can come at any time
    private static final long MAX_PARK_NANOS = TimeUnit.MILLISECONDS.toNanos(2);

    // these are only used on the main thread
    private static final Queue<FrameTask> AFTER_FRAME = new ArrayDeque<>();
    // how many frames and ticks have begun
    private static long frames;
    private static long endedFrames;
    private static volatile long ticks;
    private static CompletableFuture<?> urgent = CompletableFuture.completedFuture(null);
    private static long lastFrame = System.nanoTime();
    private static boolean canSkipFrames;
    // not in the middle of a packet or a task
    private static boolean canHandle;
    private static volatile long lastCall = System.nanoTime();

    private static volatile CompletableFuture<Void> nextTick = new CompletableFuture<>();
    // null before the first frame
    private static volatile Thread mainThread;

    /**
     * @param frame the first one that has what was there when the task was added
     */
    private record FrameTask(long frame, Runnable task) {
    }

    private GameThread() {
    }

    static <T> T call(Callable<T> task) throws Exception {
        Params due = Sync.takeDue();
        if (due != null) {
            return Sync.await(due, task);
        }
        CompletableFuture<T> result = new CompletableFuture<>();
        onCalled();
        Minecraft.getInstance().execute(() -> {
            complete(result, task);
        });
        try {
            return await(result);
        } finally {
            result.cancel(false);
            onCalled();
        }
    }

    /**
     * Has to be called on the main thread.
     */
    static <T> void complete(CompletableFuture<T> result, Callable<T> task) {
        if (result.isDone()) {
            return; // the caller has given up
        }
        try {
            result.complete(task.call());
        } catch (Throwable e) {
            result.completeExceptionally(e);
        }
    }

    /**
     * Tells that another call may follow soon, which a frame would hold up.
     */
    static void onCalled() {
        lastCall = System.nanoTime();
    }

    /**
     * Runs {@code task} until it returns 0, each time after as many ticks as it has returned. While the game draws, a call has to
     * wait for the end of the frame, so whatever can be done at once belongs into one.
     */
    static void callUntilDone(Callable<Integer> task) throws Exception {
        for (int ticks = call(task); ticks > 0; ticks = call(task)) {
            awaitTicks(ticks);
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
     * How many ticks the client has run.
     */
    static long ticks() {
        return ticks;
    }

    /**
     * Runs {@code task} after a frame that is drawn from now on, which begins at once. Has to be called on the main thread.
     */
    static void afterFrame(Runnable task) {
        // the pause after a frame belongs to it, but it's already drawn then
        AFTER_FRAME.add(new FrameTask(frames + 1, task));
    }

    /**
     * Draws one frame after the other, without a pause, until the future is done: some things only happen between them. Has
     * to be called on the main thread.
     */
    static void hurry(CompletableFuture<?> future) {
        urgent = future;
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
        ticks++;
        CompletableFuture<Void> tick = nextTick;
        nextTick = new CompletableFuture<>();
        tick.complete(null);
    }

    /**
     * Draws the frame of the loop of the game, in which others can handle what comes. The game also draws some in the middle
     * of a packet or a task, e.g. of the loading screen when a player respawns: what comes next would find the old player.
     */
    public static void drawInLoop(Runnable frame) {
        canHandle = true;
        try {
            frame.run();
        } finally {
            canHandle = false;
        }
    }

    private static void handle(Runnable handleAll) {
        canHandle = false;
        try {
            handleAll.run();
        } finally {
            canHandle = true;
        }
    }

    /**
     * Handles what comes in the pause between two frames right away, instead of after it. The pause ends if somebody waits
     * for a frame, and there is none in the middle of a packet or a task.
     *
     * @param handleAll handles the packets and the tasks that have come
     */
    public static void pause(int framesPerSecond, Runnable handleAll) {
        long nextFrame = lastFrame + (canSkipFrames ? 0 : TimeUnit.SECONDS.toNanos(1) / framesPerSecond);
        for (long now = System.nanoTime(); canHandle && now - nextFrame < 0 && !isFrameAwaited(); now = System.nanoTime()) {
            // a packet or a task ends it
            LockSupport.parkNanos(nextFrame - now);
            handle(handleAll);
        }
        lastFrame = System.nanoTime();
    }

    /**
     * Ends a pause, on any thread.
     */
    public static void wakeUp() {
        LockSupport.unpark(mainThread);
    }

    private static boolean isFrameAwaited() {
        return !AFTER_FRAME.isEmpty() || !urgent.isDone();
    }

    /**
     * Called instead of drawing each frame. The ticks go on as always: they come before it, 20 in a second.
     *
     * @param isPlaying whether the world is shown, and not still loading
     * @return whether the frame is left out, since nobody would see it. What comes was handled meanwhile, if it could be
     */
    public static boolean skipFrame(boolean isPlaying, Runnable handleAll) {
        mainThread = Thread.currentThread();
        canSkipFrames = IS_HIDDEN && isPlaying;
        long now = System.nanoTime();
        boolean isDue = now - lastFrame >= HIDDEN_FRAME_NANOS && now - lastCall >= CALL_GAP_NANOS
                || now - lastFrame >= MAX_FRAME_DELAY_NANOS;
        if (!canSkipFrames || isDue || isFrameAwaited()) {
            frames++;
            return false;
        }
        if (canHandle) {
            LockSupport.parkNanos(MAX_PARK_NANOS);
            handle(handleAll);
        }
        return true;
    }

    /**
     * Called after each pass of the game, also if it has left out the frame.
     */
    public static void onFrameEnd() {
        if (frames != endedFrames) {
            endedFrames = frames;
            Screenshots.watchTerrain();
        }
        while (!AFTER_FRAME.isEmpty() && AFTER_FRAME.peek().frame() <= frames) {
            AFTER_FRAME.remove().task().run();
        }
    }
}
