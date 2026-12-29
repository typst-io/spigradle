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

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static io.typst.scenario.Scenario.check;
import static io.typst.scenario.Scenario.continually;
import static io.typst.scenario.Scenario.delay;
import static io.typst.scenario.Scenario.eventually;
import static io.typst.scenario.Scenario.seconds;
import static io.typst.scenario.Scenario.ticks;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScenarioTest {
    @Test
    void checkShowsTheActualValue() {
        check(20.0, 20);
        check(true);
        assertEquals("expected 0, but was 3", assertThrows(AssertionError.class, () -> check(3, 0)).getMessage());
    }

    @Test
    void eventuallyWaitsUntilItIsRight() {
        AtomicInteger calls = new AtomicInteger();
        eventually(calls::incrementAndGet, 3);
        assertEquals(3, calls.get());
        eventually(() -> calls.incrementAndGet() > 5);
        assertEquals(6, calls.get());
    }

    @Test
    void eventuallyFailsWithTheLastValue() {
        AtomicInteger calls = new AtomicInteger();
        AssertionError failure = assertThrows(AssertionError.class, () -> eventually(seconds(0.2), calls::incrementAndGet, 0));
        assertEquals("expected 0, but was " + calls.get() + " after 0.2 s", failure.getMessage());
        assertTrue(calls.get() > 2);
    }

    @Test
    void eventuallyLooksAtTheEndToo() {
        AtomicInteger calls = new AtomicInteger();
        assertThrows(AssertionError.class, () -> eventually(seconds(0), () -> calls.incrementAndGet() < 0));
        assertEquals(1, calls.get());
    }

    @Test
    void otherExceptionsEndIt() {
        assertThrows(IllegalStateException.class, () -> eventually(() -> {
            throw new IllegalStateException();
        }));
    }

    @Test
    void continuallyFailsAsSoonAsItIsWrong() {
        AtomicInteger calls = new AtomicInteger();
        continually(seconds(0.2), () -> calls.incrementAndGet() > 0);
        assertTrue(calls.get() > 2);
        String message = assertThrows(AssertionError.class,
                () -> continually(seconds(30), calls::incrementAndGet, calls.get() + 1)).getMessage();
        assertTrue(message.matches("expected \\d+, but was \\d+ after 0\\.\\d s, before 30 s were over"), message);
    }

    @Test
    void delayTakesTheWholeTime() {
        long start = System.nanoTime();
        delay(seconds(0.6));
        long millis = (System.nanoTime() - start) / 1_000_000;
        assertTrue(millis >= 600 && millis < 800, millis + " ms");
        delay(ticks(0));
    }

    @Test
    void timesAreShownWithTheirUnits() {
        assertEquals("5 s", seconds(5).toString());
        assertEquals("1.5 s", seconds(1.5).toString());
        assertEquals("20 ticks", ticks(20).toString());
        assertThrows(IllegalArgumentException.class, () -> seconds(-1));
    }
}
