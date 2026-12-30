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
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Runs a server that nobody plays on, so the JVM learns which classes the server needs and which code runs often. It's told
 * to write that into a file for the next servers when it ends.
 */
public final class ServerTraining {
    private static final int POLL_MS = 100;
    private static final int MAX_MINUTES = 10;
    private static final int BELOW_NORMAL_PRIORITY = 0x4000;

    /**
     * The property with the file that names the classes that a server had after someone has played on it.
     */
    private static final String CLASSES = "scenario.classes";

    private ServerTraining() {
    }

    /**
     * @param args the ones of {@link ServerBoot}, and then the ones of the server
     */
    public static void main(String[] args) throws Exception {
        yieldToOthers();
        Path order = Path.of(args[1]);
        Files.write(order, List.of(args).subList(3, args.length));
        Thread thread = new Thread(ServerTraining::train, "training");
        thread.setDaemon(true);
        thread.start();
        ServerBoot.main(new String[]{args[0], args[1], args[2]});
    }

    /**
     * The games that run now matter more. On other systems, it's started with {@code nice}.
     */
    private static void yieldToOthers() {
        if (!System.getProperty("os.name").startsWith("Windows")) {
            return;
        }
        try {
            SymbolLookup kernel = SymbolLookup.libraryLookup("kernel32", Arena.global());
            Linker linker = Linker.nativeLinker();
            MemorySegment process = (MemorySegment) linker.downcallHandle(kernel.findOrThrow("GetCurrentProcess"),
                    FunctionDescriptor.of(ValueLayout.ADDRESS)).invokeExact();
            // the process that writes the file gets it too
            int ignored = (int) linker.downcallHandle(kernel.findOrThrow("SetPriorityClass"),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT))
                    .invokeExact(process, BELOW_NORMAL_PRIORITY);
        } catch (Throwable e) {
            System.out.println("Couldn't lower the priority: " + e);
        }
    }

    private static void train() {
        try {
            Path address = Path.of("scenario.json");
            long end = System.nanoTime() + MAX_MINUTES * 60_000_000_000L;
            while (!isReady(address)) {
                if (System.nanoTime() > end) {
                    throw new IOException("The server didn't start");
                }
                Thread.sleep(POLL_MS);
            }
            linkClasses(Path.of(System.getProperty(CLASSES)));
            call(address, "java.execute", "{\"id\": \"1\", \"timeoutMs\": 30000, \"code\": \"return Bukkit.getVersion();\"}");
            stop(address);
            Thread.sleep(MAX_MINUTES * 60_000L);
            throw new IOException("The server didn't stop");
        } catch (Exception e) {
            e.printStackTrace();
            // without the file, so nobody uses what isn't complete
            Runtime.getRuntime().halt(1);
        }
    }

    private static void stop(Path address) {
        try {
            call(address, "command.run", "{\"command\": \"stop\"}");
        } catch (IOException e) {
            // it may stop before it answers
        }
    }

    /**
     * Joining needs many classes that starting doesn't. They are only linked: the JVM writes no file at all if it has more than
     * 24,576 types of methods, and running the code of a join, with its lambdas, would be too much.
     */
    private static void linkClasses(Path names) throws IOException {
        for (String name : Files.readAllLines(names)) {
            try {
                Class.forName(name, false, ServerTraining.class.getClassLoader()).getDeclaredMethods();
            } catch (ClassNotFoundException | LinkageError ignored) {
                // it's one of a plugin
            }
        }
    }

    private static boolean isReady(Path address) {
        try {
            return call(address, "status", "{}").contains("\"ready\":true");
        } catch (IOException e) {
            return false;
        }
    }

    private static String call(Path address, String method, String params) throws IOException {
        String text = Files.readString(address);
        HttpURLConnection connection = (HttpURLConnection) URI.create(find(text, "url") + "/rpc").toURL().openConnection();
        connection.setRequestProperty("Authorization", "Bearer " + find(text, "token"));
        connection.setRequestProperty("Content-Type", "application/json");
        connection.setDoOutput(true);
        try (OutputStream out = connection.getOutputStream()) {
            out.write(("{\"jsonrpc\": \"2.0\", \"id\": 1, \"method\": \"" + method + "\", \"params\": " + params + "}")
                    .getBytes(StandardCharsets.UTF_8));
        }
        String answer;
        try (InputStream in = connection.getInputStream()) {
            answer = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        if (!answer.contains("\"result\"")) {
            // then the scenarios couldn't do it on such a server either
            throw new IOException(method + " " + params + ": " + answer);
        }
        return answer;
    }

    private static String find(String json, String name) throws IOException {
        Matcher matcher = Pattern.compile("\"" + name + "\"\\s*:\\s*\"([^\"]+)\"").matcher(json);
        if (!matcher.find()) {
            // it's still being written
            throw new IOException("There is no " + name);
        }
        return matcher.group(1);
    }
}
