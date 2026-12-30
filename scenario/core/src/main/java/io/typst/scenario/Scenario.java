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

import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * The functions of a scenario, which are imported with {@code import static io.typst.scenario.Scenario.*;}.
 *
 * <p>They only throw exceptions. The verdict and the exit code are up to who runs the scenario: {@link Main}, or JUnit.
 */
public final class Scenario {
    /**
     * For {@code hover}: next to the menu.
     */
    public static final int OUTSIDE = -999;

    private static final Span DEFAULT_TIMEOUT = seconds(5);
    // another thread of a plugin can end between two ticks
    private static final long POLL_MILLIS = 10;

    private static volatile boolean isChecked;
    // the first one
    private static final AtomicReference<AssertionError> FAILURE = new AtomicReference<>();

    private Scenario() {
    }

    /**
     * The running client of the player. It doesn't start one.
     */
    public static Client client(String playerName) {
        return Games.current().client(playerName);
    }

    /**
     * The running server.
     */
    public static Server server() {
        return Games.current().server();
    }

    /**
     * Lets time pass, e.g. a cooldown: {@code delay(ticks(20))}, {@code delay(seconds(3))}. It isn't needed after an action,
     * and {@code eventually} is better to wait for something.
     */
    public static void delay(Span time) {
        Span.Deadline deadline = time.start();
        while (!deadline.await(Games.LOOK_MILLIS)) {
            Games.requirePlayers();
        }
    }

    /**
     * Ticks of the server, 20 a second if it doesn't lag.
     */
    public static Span ticks(long count) {
        return new Span(count, Span.Unit.TICKS);
    }

    /**
     * Real time.
     */
    public static Span seconds(double count) {
        return new Span(count, Span.Unit.SECONDS);
    }

    /**
     * Fails if it isn't true now.
     */
    public static void check(boolean condition) {
        check(condition, true);
    }

    /**
     * Fails if the values aren't equal now, and shows the actual one.
     */
    public static void check(Object actual, Object expected) {
        isChecked = true;
        if (!Values.matches(actual, expected)) {
            throw fail(Values.describeMismatch(actual, expected));
        }
    }

    /**
     * Fails if it doesn't become true in 5 seconds.
     */
    public static void eventually(BooleanSupplier condition) {
        eventually(DEFAULT_TIMEOUT, condition);
    }

    /**
     * Fails if the values don't become equal in 5 seconds, and shows the last actual one.
     */
    public static void eventually(Supplier<?> actual, Object expected) {
        eventually(DEFAULT_TIMEOUT, actual, expected);
    }

    /**
     * Fails if it doesn't become true in the time.
     */
    public static void eventually(Span timeout, BooleanSupplier condition) {
        eventually(timeout, condition::getAsBoolean, true);
    }

    /**
     * Fails if the values don't become equal in the time.
     */
    public static void eventually(Span timeout, Supplier<?> actual, Object expected) {
        isChecked = true;
        Span.Deadline deadline = timeout.start();
        while (true) {
            // before the value: what comes at the very end still counts
            boolean isLast = deadline.isOver();
            Object value = actual.get();
            if (Values.matches(value, expected)) {
                return;
            }
            if (isLast) {
                throw fail(Values.describeMismatch(value, expected) + " after " + timeout);
            }
            Games.requirePlayers();
            Span.sleepMillis(POLL_MILLIS);
        }
    }

    /**
     * Fails if it isn't true during the whole time.
     */
    public static void continually(Span time, BooleanSupplier condition) {
        continually(time, condition::getAsBoolean, true);
    }

    /**
     * Fails if the values aren't equal during the whole time.
     */
    public static void continually(Span time, Supplier<?> actual, Object expected) {
        isChecked = true;
        long start = System.nanoTime();
        Span.Deadline deadline = time.start();
        while (true) {
            boolean isLast = deadline.isOver();
            Object value = actual.get();
            if (!Values.matches(value, expected)) {
                throw fail(Values.describeMismatch(value, expected)
                        + " after %.1f s, before %s were over".formatted((System.nanoTime() - start) / 1e9, time));
            }
            if (isLast) {
                return;
            }
            Games.requirePlayers();
            Span.sleepMillis(POLL_MILLIS);
        }
    }

    private static AssertionError fail(String message) {
        AssertionError failure = new AssertionError(message);
        FAILURE.compareAndSet(null, failure);
        return failure;
    }

    /**
     * The first check that was wrong, or null: the scenario may have caught it, or checked in another thread.
     */
    static AssertionError failure() {
        return FAILURE.get();
    }

    /**
     * Whether the scenario has checked anything.
     */
    static boolean isChecked() {
        return isChecked;
    }

    /**
     * Forgets the checks, for the next scenario in this process.
     */
    static void reset() {
        isChecked = false;
        FAILURE.set(null);
    }
}
