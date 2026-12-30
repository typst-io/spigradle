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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LeftoversTest {
    private static boolean leavesNothing(String text) throws Exception {
        ScenarioCode code = new ScenarioCode("Shop.java", text);
        code.compile();
        return code.leavesNothing();
    }

    @Test
    void whatScenariosUsuallyDo() throws Exception {
        assertTrue(leavesNothing("""
                record Offer(String name, int price) {
                }
                enum Kind { BUY, SELL }
                var alice = client("alice");
                alice.chat("/shop");
                List<Offer> offers = new ArrayList<>();
                for (Item item : alice.screen().slots()) {
                    if (item.name() != null && item.name().matches(".*\\\\d+")) {
                        offers.add(new Offer(item.name(), Integer.parseInt(item.name().replaceAll("\\\\D", ""))));
                    }
                }
                offers.sort(Comparator.comparingInt(Offer::price));
                int[][] grid = new int[3][];
                Offer[] array = offers.toArray(new Offer[0]);
                String text = switch (Kind.BUY) {
                    case BUY -> "a" + offers + grid.length + array.length;
                    case SELL -> String.format("%d", 1);
                };
                long start = System.currentTimeMillis();
                eventually(seconds(1), () -> alice.messages().stream().anyMatch(it -> it.contains(text)));
                Thread.sleep(1);
                try {
                    System.out.println(alice.screenshot() + " " + (System.nanoTime() - start) + new Object().getClass().getSimpleName());
                } catch (IllegalStateException e) {
                    System.err.println(e.getMessage());
                }
                var file = java.nio.file.Path.of("a");
                java.nio.file.Files.createDirectories(file.resolve("b"));
                java.nio.file.Files.writeString(file, "1", java.nio.file.StandardOpenOption.APPEND);
                if (java.nio.file.Files.exists(file) && new java.io.File("a").isFile()) {
                    System.out.printf("%s", java.nio.file.Files.readString(file));
                }
                """));
    }

    @Test
    void whatCouldStay() throws Exception {
        for (String code : new String[]{
                "new Thread(() -> {}).start();",
                "Thread.ofVirtual().start(() -> {});",
                "java.util.concurrent.CompletableFuture.runAsync(() -> {});",
                "java.util.concurrent.Executors.newCachedThreadPool();",
                "new Timer().cancel();",
                "List.of(1).parallelStream().count();",
                "System.setProperty(\"a\", \"b\");",
                "System.setOut(System.err);",
                "Locale.setDefault(Locale.KOREA);",
                "Class.forName(\"java.lang.Thread\");",
                "Runnable exit = () -> System.exit(1);",
                "Runtime.getRuntime().halt(1);",
                "java.net.http.HttpClient.newHttpClient();",
                // this process has others than the command
                "System.out.println(System.getenv(\"A\"));",
                "System.in.read();",
                "System.out.println(new ProcessBuilder[0][0]);",
                "java.lang.invoke.MethodHandles.lookup();",
                // it stays open if it isn't closed, and Windows locks it then
                "new java.io.FileWriter(\"a\");",
                "new java.io.FileInputStream(\"a\");",
                "new java.io.RandomAccessFile(\"a\", \"r\");",
                "new java.io.PrintStream(\"a\");",
                "java.nio.file.Files.newBufferedWriter(java.nio.file.Path.of(\"a\"));",
                "java.nio.file.Files.lines(java.nio.file.Path.of(\"a\"));",
                "java.nio.file.Files.list(java.nio.file.Path.of(\"a\"));",
                "new Scanner(java.nio.file.Path.of(\"a\"));",
                "new Formatter(\"a\");",
        }) {
            assertFalse(leavesNothing(code), code);
        }
    }
}
