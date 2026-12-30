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

import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemPacket;

import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Keeps a fast scenario from sending more packets than a server accepts: Paper disconnects a player who has sent more than
 * 500 in a second, on average over 7 seconds. And it ignores a right click if there have been 9 of their packets in 0.3
 * seconds, see {@code spam-limiter} in its configuration.
 */
public final class PacketLimit {
    // some less, since what the game sends by itself isn't waited for
    private static final int MAX_PACKETS = 400 * 7;
    private static final long PART_NANOS = TimeUnit.MILLISECONDS.toNanos(100);
    private static final int PARTS = 70;
    private static final int WAIT_MS = 10;

    // there has to be room for a whole click: up to two packets for each hand
    private static final int MAX_RIGHT_CLICK_PACKETS = 9 - 4 + 1;
    private static final long RIGHT_CLICK_PART_NANOS = TimeUnit.MILLISECONDS.toNanos(10);
    // some longer than the server looks at, since the packets don't arrive evenly
    private static final int RIGHT_CLICK_PARTS = 35;

    private static final PacketLimit ALL = ofAll(System::nanoTime);
    private static final PacketLimit RIGHT_CLICKS = ofRightClicks(System::nanoTime);

    private final LongSupplier clock;
    private final int max;
    private final long partNanos;
    // how many were sent in each of the last parts, and the number of the latest one
    private final int[] counts;
    private long latest;
    private int sum;

    private PacketLimit(LongSupplier clock, int max, long partNanos, int parts) {
        this.clock = clock;
        this.max = max;
        this.partNanos = partNanos;
        counts = new int[parts];
        latest = Math.floorDiv(clock.getAsLong(), partNanos);
    }

    static PacketLimit ofAll(LongSupplier clock) {
        return new PacketLimit(clock, MAX_PACKETS, PART_NANOS, PARTS);
    }

    static PacketLimit ofRightClicks(LongSupplier clock) {
        return new PacketLimit(clock, MAX_RIGHT_CLICK_PACKETS, RIGHT_CLICK_PART_NANOS, RIGHT_CLICK_PARTS);
    }

    /**
     * Called for each packet that the client sends, on any thread.
     */
    public static void onSent(Packet<?> packet) {
        ALL.add();
        if (packet instanceof ServerboundUseItemOnPacket || packet instanceof ServerboundUseItemPacket) {
            RIGHT_CLICKS.add();
        }
    }

    /**
     * Waits until there is room for some more packets.
     */
    static void await() throws InterruptedException {
        while (ALL.isReached()) {
            Thread.sleep(WAIT_MS);
        }
    }

    /**
     * Whether the server would ignore a right click now.
     */
    static boolean isRightClickIgnored() {
        return RIGHT_CLICKS.isReached();
    }

    synchronized void add() {
        forgetOld();
        counts[(int) Math.floorMod(latest, (long) counts.length)]++;
        sum++;
    }

    synchronized boolean isReached() {
        forgetOld();
        return sum >= max;
    }

    private void forgetOld() {
        long now = Math.floorDiv(clock.getAsLong(), partNanos);
        for (long left = Math.min(now - latest, counts.length); left > 0; left--) {
            int index = (int) Math.floorMod(now - left + 1, (long) counts.length);
            sum -= counts[index];
            counts[index] = 0;
        }
        latest = now;
    }
}
