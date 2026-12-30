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

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Tells whether another thread has worked, e.g. since a plugin gave it something to do: then more may come of a command or
 * an action. It doesn't notice a thread that only looks for work now and then.
 */
final class OtherThreads {
    // what the server, the JVM and this plugin do all the time. The chat has its own way, see SyncMarker
    private static final Pattern IGNORED = Pattern.compile("Server thread|Netty (\\w+ )?(Server )?IO #\\d+|Log4j2-.*|spark-.*"
            + "|Paper (Watchdog Thread|Common Worker .*|I/O Worker .*|Async Command Builder .*|Async Task Handler .*)"
            + "|PaperFilledProfileCache.*|Worker-Main-\\d+|Dimension-Data-IO-.*|Async Chat Thread.*|Timer hack thread"
            + "|Craft Async Scheduler Management Thread|Yggdrasil Key Fetcher|Common-Cleaner|JNA Cleaner|Finalizer"
            + "|Reference Handler|Signal Dispatcher|Notification Thread|Attach Listener|VirtualThread-unblocker"
            + "|scenario-(bridge|warm-up)|HTTP-Dispatcher|idle-timeout-task|Keep-Alive-Timer|DestroyJavaVM");

    private final ThreadMXBean threads = ManagementFactory.getThreadMXBean();

    /**
     * What the threads have done until a moment.
     *
     * @param waits   how often each thread has started to wait, negative while it runs
     * @param started how many have been started
     */
    record Moment(Map<Long, Long> waits, long started) {
    }

    /**
     * It takes less than 0.1 ms, and can be called on any thread.
     */
    Moment look() {
        Map<Long, Long> waits = new HashMap<>();
        // before the threads, or one that starts meanwhile would be missed
        long started = threads.getTotalStartedThreadCount();
        long ignored = 0;
        for (ThreadInfo thread : threads.getThreadInfo(threads.getAllThreadIds())) {
            if (thread == null) {
                // it has just ended
                continue;
            }
            if (IGNORED.matcher(thread.getThreadName()).matches()) {
                ignored++;
                continue;
            }
            boolean isWaiting = thread.getThreadState() == Thread.State.WAITING
                    || thread.getThreadState() == Thread.State.TIMED_WAITING;
            long count = thread.getWaitedCount() + thread.getBlockedCount();
            // what waits for the network runs too, as Java sees it, so only a change tells something
            waits.put(thread.getThreadId(), isWaiting ? count : -1 - count);
        }
        // the pools of the server and of the bridge start some too
        return new Moment(waits, started - ignored);
    }

    /**
     * Whether a thread has worked between the two moments, or has begun to.
     */
    static boolean haveWorked(Moment before, Moment after) {
        return after.started > before.started || !before.waits.entrySet().containsAll(after.waits.entrySet());
    }
}
