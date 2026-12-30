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
import io.typst.scenario.bridge.RpcHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.protocol.common.custom.DiscardedPayload;
import net.minecraft.network.protocol.game.ServerboundClientCommandPacket;
import net.minecraft.resources.Identifier;

import java.util.Map;
import java.util.Queue;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Waits until the server has handled what the player did, and the client has got what came of it.
 *
 * <p>The server handles the packets of a player in their order, and so does the client with its answers. So whatever the
 * server sent before it answers a marker is already here when the answer comes. The plugin answers when it has handled the
 * commands and the chat: at once, or at the end of the tick if the tick still has something to do. Without the plugin, the
 * statistics of the player are the marker, twice: they don't wait for a chat message that a plugin holds up.
 */
public final class Sync {
    private static final Identifier CHANNEL = Identifier.fromNamespaceAndPath("scenario", "sync");
    private static final int TIMEOUT_SECONDS = 10;
    private static final int POLL_MS = 100;

    // what to do when they are answered, which is in their order
    private static final Queue<Runnable> MARKERS = new ConcurrentLinkedQueue<>();
    private static final Queue<Runnable> STATISTICS = new ConcurrentLinkedQueue<>();
    private static ClientPacketListener lastConnection;
    private static final ThreadLocal<Params> DUE = new ThreadLocal<>();

    private Sync() {
    }

    static Object handle(Params params) throws Exception {
        await(params, null);
        return Map.of();
    }

    /**
     * Handles a request with the syncs that it asks for. The one before it is done together with its first
     * {@link GameThread#call}: the main thread may be about to draw a frame, and a call of its own would have to wait for the end
     * of it.
     */
    static RpcHandler around(RpcHandler handler) {
        return params -> {
            if (params.getBoolean("syncBefore", false)) {
                DUE.set(params);
            }
            Object result;
            try {
                result = handler.handle(params);
            } finally {
                DUE.remove();
            }
            if (params.getBoolean("syncAfter", false)) {
                try {
                    await(params, null);
                } catch (RpcException e) {
                    if (Minecraft.getInstance().player != null) {
                        throw e;
                    }
                    // it has made the player leave, which the next request tells
                }
            }
            return result;
        };
    }

    /**
     * For a handler that doesn't need the main thread by itself.
     */
    static RpcHandler before(RpcHandler handler) {
        return params -> {
            Params due = takeDue();
            if (due != null) {
                await(due, null);
            }
            return handler.handle(params);
        };
    }

    /**
     * The params of the request that this thread handles if a sync has to come before the next call on the main thread. It's
     * only told once.
     */
    static Params takeDue() {
        Params due = DUE.get();
        DUE.remove();
        return due;
    }

    /**
     * @param task runs on the main thread in the same turn in which the answer of the server is handled, or null
     */
    static <T> T await(Params params, Callable<T> task) throws Exception {
        // it comes after each action, so a loop of them is slowed down here
        PacketLimit.await();
        while (Keys.isUntold()) {
            // the marker would overtake the keys
            GameThread.awaitTicks(1);
        }
        if (params.getBoolean("plugin", true)) {
            return await(MARKERS, new ServerboundCustomPayloadPacket(new DiscardedPayload(CHANNEL)), task);
        }
        // twice: the first answer can overtake a command
        await(STATISTICS, new ServerboundClientCommandPacket(ServerboundClientCommandPacket.Action.REQUEST_STATS), null);
        return await(STATISTICS, new ServerboundClientCommandPacket(ServerboundClientCommandPacket.Action.REQUEST_STATS), task);
    }

    private static <T> T await(Queue<Runnable> waiting, Packet<?> marker, Callable<T> task) throws Exception {
        CompletableFuture<T> result = new CompletableFuture<>();
        // not in the middle of a packet: the task may open a screen, which draws a frame
        Runnable onAnswer = task == null ? () -> result.complete(null)
                : () -> Minecraft.getInstance().schedule(() -> GameThread.complete(result, task));
        ClientPacketListener connection = send(waiting, marker, onAnswer);
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
        try {
            while (true) {
                try {
                    return result.get(POLL_MS, TimeUnit.MILLISECONDS);
                } catch (ExecutionException e) {
                    throw e.getCause() instanceof Exception cause ? cause : e;
                } catch (TimeoutException e) {
                    if (!connection.getConnection().isConnected()) {
                        throw new RpcException("The player isn't in a world");
                    }
                    if (System.nanoTime() - end >= 0) {
                        throw new RpcException("The server didn't answer the client for " + TIMEOUT_SECONDS
                                + " seconds. Its main thread may be blocked: see its log");
                    }
                }
            }
        } finally {
            result.cancel(false);
            GameThread.onCalled();
        }
    }

    /**
     * Sends the marker on the thread of the caller: what the player did before was sent when its call has returned.
     */
    private static synchronized ClientPacketListener send(Queue<Runnable> waiting, Packet<?> marker, Runnable onAnswer)
            throws RpcException {
        ClientPacketListener connection = ScenarioMod.player().connection;
        if (connection != lastConnection) {
            MARKERS.clear();
            STATISTICS.clear();
            lastConnection = connection;
        }
        GameThread.onCalled();
        waiting.add(onAnswer);
        connection.send(marker);
        return connection;
    }

    /**
     * Whether it's the answer to a marker, which nothing else handles.
     */
    public static boolean isMarker(CustomPacketPayload payload) {
        return payload.type().id().equals(CHANNEL);
    }

    public static void onMarker() {
        complete(MARKERS);
    }

    public static void onStatistics() {
        complete(STATISTICS);
    }

    private static void complete(Queue<Runnable> waiting) {
        Runnable onAnswer = waiting.poll();
        if (onAnswer != null) {
            onAnswer.run();
        }
    }
}
