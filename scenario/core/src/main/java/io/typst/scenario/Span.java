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

package io.typst.scenario;

import java.math.BigDecimal;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;

/**
 * A time with its unit, made by {@link Scenario#ticks} or {@link Scenario#seconds}.
 *
 * <p>It's a record, not an interface: a lambda could be an interface with one method, and the overloads of
 * {@code eventually} would be ambiguous.
 */
public record Span(double count, Unit unit) {
    enum Unit {
        TICKS, SECONDS
    }

    /**
     * Whether a time that has started is over.
     */
    interface Deadline {
        boolean isOver();
    }

    public Span {
        if (!(count >= 0)) {
            throw new IllegalArgumentException("A time can't be negative: " + count);
        }
    }

    Deadline start() {
        if (unit == Unit.SECONDS) {
            long end = System.nanoTime() + (long) (count * TimeUnit.SECONDS.toNanos(1));
            return () -> System.nanoTime() - end >= 0;
        }
        // only the game knows when its ticks are over
        CompletableFuture<Void> ticks = CompletableFuture.runAsync(this::sleep, task -> Thread.ofVirtual().start(task));
        return () -> {
            if (ticks.isCompletedExceptionally()) {
                try {
                    ticks.join();
                } catch (CompletionException e) {
                    throw e.getCause() instanceof ScenarioException cause ? cause : e;
                }
            }
            return ticks.isDone();
        };
    }

    void sleep() {
        if (unit == Unit.TICKS) {
            if (count >= 1) {
                Games.current().waitTicks((int) count);
            }
            return;
        }
        sleepMillis((long) (count * 1000));
    }

    static void sleepMillis(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            throw new ScenarioException("Cancelled", e);
        }
    }

    @Override
    public String toString() {
        String number = BigDecimal.valueOf(count).stripTrailingZeros().toPlainString();
        return unit == Unit.SECONDS ? number + " s" : number + (count == 1 ? " tick" : " ticks");
    }
}
