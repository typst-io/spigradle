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

package io.typst.scenario.paper;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OtherThreadsTest {
    private final OtherThreads threads = new OtherThreads();
    private final ExecutorService pool = Executors.newFixedThreadPool(1, task -> new Thread(task, "a pool of a plugin"));

    @AfterEach
    void stop() {
        pool.shutdownNow();
    }

    @Test
    void aPoolThatGotATask() throws Exception {
        pool.submit(() -> {
        }).get();
        // until it waits again
        Thread.sleep(50);
        OtherThreads.Moment before = threads.look();
        CountDownLatch end = new CountDownLatch(1);
        pool.submit(() -> {
            // it's busy for a while, or already done
            end.countDown();
        });
        end.await();
        assertTrue(OtherThreads.haveWorked(before, threads.look()));
    }

    @Test
    void aThreadThatHasAlreadyEnded() throws Exception {
        OtherThreads.Moment before = threads.look();
        Thread thread = new Thread(() -> {
        });
        thread.start();
        thread.join();
        assertTrue(OtherThreads.haveWorked(before, threads.look()));
    }

    @Test
    void threadsOfTheServerAreIgnored() {
        CountDownLatch end = new CountDownLatch(1);
        List<Thread> started = Stream.of("Netty NIO IO #0", "Netty Epoll Server IO #12", "Worker-Main-3", "Paper Watchdog Thread",
                "Craft Async Scheduler Management Thread", "scenario-bridge", "a pool of a plugin").map(name -> {
            Thread thread = new Thread(() -> {
                try {
                    end.await();
                } catch (InterruptedException ignored) {
                    // it ends
                }
            }, name);
            thread.setDaemon(true);
            thread.start();
            return thread;
        }).toList();
        OtherThreads.Moment moment = threads.look();
        end.countDown();
        assertEquals(List.of("a pool of a plugin"), started.stream().filter(it -> moment.waits().containsKey(it.threadId()))
                .map(Thread::getName).toList());
    }
}
