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

package io.typst.scenario.boot;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Starts Paper in two steps, to be quick when a plugin has changed: what doesn't depend on the plugins and the world is done
 * while the old server still saves its world, or even before.
 *
 * <p>It's on the class path of the server, so it must not contain anything that a plugin could take for its own.
 */
public final class ServerBoot {
    /**
     * Doesn't do anything before the order. Paper runs the bootstrapper of a {@code paper-plugin.yml} while it fills the
     * registries, so it has to know such a plugin by then.
     */
    static final String LATE = "late";
    static final String EARLY = "early";

    private static final String LOGGING = "log4j2.configurationFile";
    private static final int POLL_MS = 5;
    // it takes 0.8 GB of memory
    private static final long MAX_WAIT_NANOS = 3 * 60 * 1_000_000_000L;

    private ServerBoot() {
    }

    /**
     * @param args the main class of the server, the file that will have its arguments, one in each line, and {@link #EARLY}
     *             or {@link #LATE}
     */
    public static void main(String[] args) throws Exception {
        // it also tells java.util.logging what to use, which has to happen first
        Class<?> server = Class.forName(args[0]);
        boolean isEarly = args[2].equals(EARLY);
        PrintStream out = System.out;
        PrintStream err = System.err;
        if (isEarly) {
            prepare();
        }
        List<String> order = awaitOrder(Path.of(args[1]));
        if (order == null) {
            // nobody needs it anymore
            Runtime.getRuntime().halt(0);
        }
        if (isEarly) {
            startLogging(out, err);
        }
        server.getMethod("main", String[].class).invoke(null, (Object) order.toArray(String[]::new));
    }

    /**
     * What the server does first, and only once. The old server still writes into {@code logs/latest.log}.
     */
    private static void prepare() throws ReflectiveOperationException, InterruptedException {
        System.setProperty(LOGGING, "classpath:scenario-boot-log4j2.xml");
        call("net.minecraft.SharedConstants", "tryDetectVersion");
        // what the server does itself again, but quicker the second time
        Thread others = new Thread(() -> {
            try {
                // it asks the system about the hardware
                call("net.minecraft.CrashReport", "preload");
                Class.forName("ca.spottedleaf.dataconverter.minecraft.datatypes.MCTypeRegistry");
            } catch (ReflectiveOperationException ignored) {
                // this version doesn't have it
            }
        }, "scenario-boot");
        others.start();
        call("net.minecraft.server.Bootstrap", "bootStrap");
        call("net.minecraft.server.Bootstrap", "validate");
        others.join();
    }

    private static void startLogging(PrintStream out, PrintStream err) throws ReflectiveOperationException {
        // the server has replaced them by ones that log, which its logger must not write to
        PrintStream loggedOut = System.out;
        PrintStream loggedErr = System.err;
        System.setOut(out);
        System.setErr(err);
        System.clearProperty(LOGGING);
        call("org.apache.logging.log4j.core.config.Configurator", "reconfigure");
        System.setOut(loggedOut);
        System.setErr(loggedErr);
    }

    private static void call(String type, String method) throws ReflectiveOperationException {
        Class.forName(type).getMethod(method).invoke(null);
    }

    /**
     * @return null if it didn't come
     */
    private static List<String> awaitOrder(Path file) throws InterruptedException {
        long end = System.nanoTime() + MAX_WAIT_NANOS;
        while (System.nanoTime() < end) {
            try {
                // whoever writes it moves it here at once
                List<String> lines = Files.readAllLines(file);
                Files.delete(file);
                return lines;
            } catch (IOException e) {
                // it isn't there yet, or a virus scanner looks at it
                Thread.sleep(POLL_MS);
            }
        }
        return null;
    }
}
