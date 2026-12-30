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
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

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

        /**
         * Waits until the time is over, but not much longer than {@code millis}.
         *
         * @return whether it's over
         */
        boolean await(long millis);
    }

    private record Clock(long end) implements Deadline {
        @Override
        public boolean isOver() {
            return end - System.nanoTime() <= 0;
        }

        @Override
        public boolean await(long millis) {
            long rest = TimeUnit.NANOSECONDS.toMillis(end - System.nanoTime()) + 1;
            sleepMillis(Math.clamp(rest, 0, millis));
            return isOver();
        }
    }

    private record TickClock(CompletableFuture<Void> ticks) implements Deadline {
        @Override
        public boolean isOver() {
            return ticks.isDone() && await(0);
        }

        @Override
        public boolean await(long millis) {
            try {
                ticks.get(millis, TimeUnit.MILLISECONDS);
                return true;
            } catch (TimeoutException e) {
                return false;
            } catch (ExecutionException e) {
                throw e.getCause() instanceof ScenarioException cause ? cause : new IllegalStateException(e.getCause());
            } catch (InterruptedException e) {
                throw new ScenarioException("Cancelled", e);
            }
        }
    }

    public Span {
        if (!(count >= 0)) {
            throw new IllegalArgumentException("A time can't be negative: " + count);
        }
    }

    Deadline start() {
        if (unit == Unit.SECONDS) {
            return new Clock(System.nanoTime() + (long) (count * TimeUnit.SECONDS.toNanos(1)));
        }
        if (count < 1) {
            return new TickClock(CompletableFuture.completedFuture(null));
        }
        // not in the thread: it may only start after the scenario
        Games games = Games.current();
        // only the game knows when its ticks are over
        return new TickClock(CompletableFuture.runAsync(() -> games.waitTicks((int) count), task -> Thread.ofVirtual().start(task)));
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
