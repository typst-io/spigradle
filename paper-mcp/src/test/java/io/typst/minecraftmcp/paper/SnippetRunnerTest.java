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

package io.typst.minecraftmcp.paper;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.typst.minecraftmcp.bridge.BridgeServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Calls the snippets over HTTP like the MCP server does. The test is the main thread of the game.
 */
@Timeout(30)
// public for the snippets
public class SnippetRunnerTest {
    private record Task(int dueTick, Runnable action) {
    }

    // what the snippets change in the game
    public static final List<String> changes = new CopyOnWriteArrayList<>();
    public static CountDownLatch entered;
    public static CountDownLatch left;
    private static final String IMPORT = "import static " + SnippetRunnerTest.class.getName() + ".*;\n";
    private static final String CHANGES_FOREVER = """
            try {
                while (true) {
                    changes.add("change");
                    wait(1);
                }
            } finally {
                changes.add("finally");
                wait(2);
                changes.add("end");
            }""";

    @TempDir
    Path directory;
    private final ServerClasses classes = new ServerClasses(getClass().getClassLoader(), List::of);
    private final SnippetCompiler compiler = new SnippetCompiler(classes);
    private final Queue<Task> tasks = new ConcurrentLinkedQueue<>();
    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    private volatile int tick;
    private BridgeServer server;
    private JsonObject discovery;

    @BeforeEach
    void setUp() throws IOException {
        changes.clear();
        SnippetRunner snippets = new SnippetRunner(classes, compiler,
                (task, ticks) -> tasks.add(new Task(tick + Math.max(1, ticks), task)),
                task -> tasks.add(new Task(tick, task)), Logger.getLogger("test"));
        Path file = directory.resolve(BridgeServer.FILE_NAME);
        server = BridgeServer.start(file, Map.of(
                "java.execute", params -> {
                    int timeoutMs = params.getInt("timeoutMs", 20_000);
                    return snippets.execute(params, timeoutMs, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs));
                },
                "java.cancel", snippets::cancel
        ));
        discovery = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
    }

    @AfterEach
    void tearDown() {
        server.close();
        compiler.close();
    }

    private CompletableFuture<HttpResponse<String>> post(String method, Map<String, Object> params) {
        JsonObject json = new JsonObject();
        params.forEach((name, value) -> {
            if (value instanceof Number number) {
                json.addProperty(name, number);
            } else {
                json.addProperty(name, value.toString());
            }
        });
        JsonObject body = new JsonObject();
        body.addProperty("method", method);
        body.add("params", json);
        return http.sendAsync(HttpRequest.newBuilder(URI.create(discovery.get("url").getAsString() + "/rpc"))
                .header("Authorization", "Bearer " + discovery.get("token").getAsString())
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build(), HttpResponse.BodyHandlers.ofString());
    }

    /**
     * Returns when the snippet waits for the main thread.
     */
    private CompletableFuture<HttpResponse<String>> execute(String id, String code) throws InterruptedException {
        int count = tasks.size();
        CompletableFuture<HttpResponse<String>> answer = post("java.execute", Map.of("id", id, "code", IMPORT + code));
        awaitTasks(count + 1);
        return answer;
    }

    private void awaitTasks(int count) throws InterruptedException {
        while (tasks.size() < count) {
            Thread.sleep(5);
        }
    }

    private void tick(int count) {
        for (int i = 0; i < count; i++) {
            tick++;
            List<Task> due = tasks.stream().filter(task -> task.dueTick <= tick).toList();
            tasks.removeAll(due);
            due.forEach(task -> task.action.run());
        }
    }

    private String cancel(String id) throws Exception {
        return post("java.cancel", Map.of("id", id)).get().body();
    }

    @Test
    void cancelStopsItAtItsWait() throws Exception {
        CompletableFuture<HttpResponse<String>> answer = execute("a", CHANGES_FOREVER);
        tick(3);
        assertEquals(Collections.nCopies(3, "change"), changes);
        // the MCP server drops the connection, which the plugin doesn't notice
        answer.cancel(true);
        tick(1);
        assertEquals(Collections.nCopies(4, "change"), changes);

        assertEquals("{\"result\":{}}", cancel("a"));
        tick(1);
        assertEquals("finally", changes.get(4));
        // it doesn't end the finally
        assertEquals("{\"result\":{}}", cancel("a"));
        tick(10);
        assertEquals(List.of("change", "change", "change", "change", "finally", "end"), changes);
    }

    @Test
    void cancelStopsOnlyTheOneWithTheId() throws Exception {
        CompletableFuture<HttpResponse<String>> first = execute("a", "wait(2);\nchanges.add(\"a\");");
        CompletableFuture<HttpResponse<String>> second = execute("b", "wait(2);\nchanges.add(\"b\");\nreturn 1;");
        tick(1);
        cancel("a");
        tick(5);
        assertEquals("{\"error\":\"Cancelled\"}", first.get().body());
        assertEquals("{\"result\":{\"value\":1}}", second.get().body());
        assertEquals(List.of("b"), changes);
    }

    @Test
    void cancelledBeforeItsFirstTick() throws Exception {
        for (String code : List.of(CHANGES_FOREVER, "changes.add(\"no wait\")")) {
            CompletableFuture<HttpResponse<String>> answer = execute("a", code);
            assertEquals("{\"result\":{}}", cancel("a"));
            assertEquals("{\"error\":\"Cancelled\"}", answer.get().body());
            tick(5);
            assertEquals(List.of(), changes);
        }
    }

    @Test
    void cancelOvertakesItsCall() throws Exception {
        assertEquals("{\"result\":{}}", cancel("a"));
        assertEquals("{\"error\":\"Cancelled\"}",
                post("java.execute", Map.of("id", "a", "code", IMPORT + "changes.add(\"change\")")).get().body());
        assertTrue(tasks.isEmpty());

        // the others run
        CompletableFuture<HttpResponse<String>> answer = execute("b", "changes.add(\"b\")");
        tick(1);
        assertEquals("{\"result\":{\"value\":true}}", answer.get().body());
        assertEquals(List.of("b"), changes);
    }

    @Test
    void cancelAfterTheEndDoesNothing() throws Exception {
        CompletableFuture<HttpResponse<String>> answer = execute("a", "try { wait(1); return 1; } finally { changes.add(\"finally\"); }");
        tick(2);
        assertEquals("{\"result\":{\"value\":1}}", answer.get().body());
        assertEquals("{\"result\":{}}", cancel("a"));
        assertEquals("{\"result\":{}}", cancel("unknown"));
        assertEquals("{\"error\":\"Missing parameter: id\"}", post("java.cancel", Map.of()).get().body());
        tick(5);
        assertEquals(List.of("finally"), changes);
    }

    @Test
    void cancelDoesntWaitForTheMainThread() throws Exception {
        entered = new CountDownLatch(1);
        left = new CountDownLatch(1);
        CompletableFuture<HttpResponse<String>> answer = execute("a", """
                entered.countDown();
                left.await();
                changes.add("until the wait");
                wait(1);
                changes.add("after the wait");""");
        CompletableFuture<Void> mainThread = CompletableFuture.runAsync(() -> tick(1));
        entered.await();
        assertEquals("{\"result\":{}}", cancel("a"));
        assertEquals("{\"error\":\"Cancelled\"}", answer.get().body());
        left.countDown();
        mainThread.get();
        tick(5);
        assertEquals(List.of("until the wait"), changes);
    }

    @Test
    void stopsWhatTakesTooLong() throws Exception {
        // the first one takes longer to compile
        compiler.compile("1", null);
        // an older MCP server gives no id
        CompletableFuture<HttpResponse<String>> answer =
                post("java.execute", Map.of("code", IMPORT + CHANGES_FOREVER, "timeoutMs", 1500));
        awaitTasks(1);
        tick(2);
        assertEquals("{\"error\":\"It didn't finish in 1500 ms, and was stopped at a wait(). Raise `timeoutMs` if it needs more\"}",
                answer.get().body());
        tick(10);
        assertEquals(List.of("change", "change", "finally", "end"), changes);
    }
}
