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

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PacketLimitTest {
    // nanoTime can be negative
    private long now = -TimeUnit.SECONDS.toNanos(3);
    private final PacketLimit limit = PacketLimit.ofAll(() -> now);

    private void send(int count) {
        for (int i = 0; i < count; i++) {
            limit.add();
        }
    }

    @Test
    void onlyTheLastSecondsCount() {
        send(2799);
        assertFalse(limit.isReached());
        send(1);
        assertTrue(limit.isReached());
        now += TimeUnit.MILLISECONDS.toNanos(6800);
        assertTrue(limit.isReached());
        now += TimeUnit.MILLISECONDS.toNanos(300);
        assertFalse(limit.isReached());
    }

    @Test
    void theServerNeverGetsMoreRightClicksThanItHandles() {
        PacketLimit clicks = PacketLimit.ofRightClicks(() -> now);
        List<Long> sent = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            while (clicks.isReached()) {
                now += TimeUnit.MILLISECONDS.toNanos(1);
            }
            // two for each hand
            for (int j = 0; j < 4; j++) {
                clicks.add();
                sent.add(now);
            }
        }
        for (long first : sent) {
            long end = first + TimeUnit.MILLISECONDS.toNanos(300);
            assertTrue(sent.stream().filter(it -> it >= first && it < end).count() <= 9);
        }
        // a click that does something has one packet, and five of them don't wait
        now += TimeUnit.SECONDS.toNanos(1);
        for (int i = 0; i < 5; i++) {
            assertFalse(clicks.isReached());
            clicks.add();
        }
    }

    @Test
    void aSteadyRateBelowTheLimitIsNotSlowedDown() {
        for (int i = 0; i < 300; i++) {
            send(39);
            now += TimeUnit.MILLISECONDS.toNanos(100);
            assertFalse(limit.isReached());
        }
        // a long pause forgets everything
        now += TimeUnit.HOURS.toNanos(1);
        send(2799);
        assertFalse(limit.isReached());
    }
}
