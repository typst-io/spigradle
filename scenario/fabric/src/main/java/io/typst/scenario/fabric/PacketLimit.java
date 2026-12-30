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

import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Keeps a fast scenario from sending more packets than a server accepts: Paper disconnects a player who has sent more than
 * 500 in a second, on average over 7 seconds.
 */
public final class PacketLimit {
    // some less, since what the game sends by itself isn't waited for
    private static final int MAX_PACKETS = 400 * 7;
    private static final long PART_NANOS = TimeUnit.MILLISECONDS.toNanos(100);
    private static final int PARTS = 70;
    private static final int WAIT_MS = 10;

    private static final PacketLimit INSTANCE = new PacketLimit(System::nanoTime);

    private final LongSupplier clock;
    // how many were sent in each of the last parts, and the number of the latest one
    private final int[] counts = new int[PARTS];
    private long latest;
    private int sum;

    PacketLimit(LongSupplier clock) {
        this.clock = clock;
        latest = clock.getAsLong() / PART_NANOS;
    }

    /**
     * Called for each packet that the client sends, on any thread.
     */
    public static void onSent() {
        INSTANCE.add();
    }

    /**
     * Waits until there is room for some more packets.
     */
    static void await() throws InterruptedException {
        while (INSTANCE.isReached()) {
            Thread.sleep(WAIT_MS);
        }
    }

    synchronized void add() {
        forgetOld();
        counts[(int) Math.floorMod(latest, (long) PARTS)]++;
        sum++;
    }

    synchronized boolean isReached() {
        forgetOld();
        return sum >= MAX_PACKETS;
    }

    private void forgetOld() {
        long now = clock.getAsLong() / PART_NANOS;
        for (long left = Math.min(now - latest, PARTS); left > 0; left--) {
            int index = (int) Math.floorMod(now - left + 1, (long) PARTS);
            sum -= counts[index];
            counts[index] = 0;
        }
        latest = now;
    }
}
