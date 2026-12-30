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
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.protocol.common.custom.DiscardedPayload;
import net.minecraft.network.protocol.game.ServerboundClientCommandPacket;
import net.minecraft.resources.Identifier;

import java.util.ArrayDeque;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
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

    // both are only used on the main thread, and are answered in their order
    private static final Queue<CompletableFuture<Void>> MARKERS = new ArrayDeque<>();
    private static final Queue<CompletableFuture<Void>> STATISTICS = new ArrayDeque<>();
    private static ClientPacketListener lastConnection;

    private Sync() {
    }

    static Object handle(Params params) throws Exception {
        // it comes after each action, so a loop of them is slowed down here
        PacketLimit.await();
        // twice: the first answer can overtake a command
        for (int left = params.getBoolean("plugin", true) ? 1 : 2; left > 0; left--) {
            await(params.getBoolean("plugin", true));
        }
        return Map.of();
    }

    private static void await(boolean hasPlugin) throws Exception {
        CompletableFuture<Void> answer = new CompletableFuture<>();
        ClientPacketListener connection = GameThread.call(() -> {
            ClientPacketListener current = ScenarioMod.player().connection;
            if (current != lastConnection) {
                MARKERS.clear();
                STATISTICS.clear();
                lastConnection = current;
            }
            if (hasPlugin) {
                MARKERS.add(answer);
                current.send(new ServerboundCustomPayloadPacket(new DiscardedPayload(CHANNEL)));
            } else {
                STATISTICS.add(answer);
                current.send(new ServerboundClientCommandPacket(ServerboundClientCommandPacket.Action.REQUEST_STATS));
            }
            return current;
        });
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
        while (true) {
            try {
                answer.get(POLL_MS, TimeUnit.MILLISECONDS);
                return;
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

    private static void complete(Queue<CompletableFuture<Void>> waiting) {
        CompletableFuture<Void> answer = waiting.poll();
        if (answer != null) {
            answer.complete(null);
        }
    }
}
