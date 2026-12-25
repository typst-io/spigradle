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

package io.typst.minecraftmcp.server;

import io.modelcontextprotocol.modern.McpSchema.CallToolRequest;
import io.modelcontextprotocol.modern.McpSchema.CallToolResult;
import io.modelcontextprotocol.modern.McpSchema.TextContent;
import io.modelcontextprotocol.modern.server.McpSyncResponse;
import io.typst.minecraftmcp.bridge.RpcException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(30)
class ToolsTest {
    private interface Action {
        void run() throws Exception;
    }

    @TempDir
    Path dir;
    private final ScheduledExecutorService later = Executors.newSingleThreadScheduledExecutor();
    private Tools tools;

    @BeforeEach
    void setUp() {
        tools = new Tools(new Game("server", dir.resolve("server")), new Game("client", dir.resolve("client")));
    }

    @AfterEach
    void tearDown() {
        later.shutdownNow();
    }

    private void later(Action action) {
        later.schedule(() -> {
            action.run();
            return null;
        }, 400, TimeUnit.MILLISECONDS);
    }

    private String call(String tool, Map<String, Object> args) {
        var response = tools.find(null, tool).handler().call(null, CallToolRequest.builder(tool).arguments(args).build());
        CallToolResult result = (CallToolResult) ((McpSyncResponse.Result<?>) response).result();
        return (Boolean.TRUE.equals(result.isError()) ? "ERROR " : "") + ((TextContent) result.content().get(0)).text();
    }

    private static void answer(FakeGame game) {
        game.handlers.put("java.execute", params -> Map.of("value", params.getString("code")));
    }

    @Test
    void javaWaitsForTheServerToStart() throws Exception {
        assertTrue(call("execute_java", Map.of("code", "1", "timeoutMs", 200)).startsWith("ERROR The server isn't running"));
        FakeGame[] server = new FakeGame[1];
        later(() -> {
            server[0] = FakeGame.start(dir.resolve("server"));
            answer(server[0]);
        });
        assertEquals("{\"value\":\"1\"}", call("execute_java", Map.of("code", "1")));
        server[0].close();
    }

    @Test
    void javaIsToldWhereTheClientRuns() throws Exception {
        try (FakeGame server = FakeGame.start(dir.resolve("server"))) {
            server.handlers.put("java.execute", params -> Map.of("value", params.getString("clientDirectory")));
            assertTrue(call("execute_java", Map.of("code", "1"))
                    .contains(dir.resolve("client").toAbsolutePath().toString().replace("\\", "\\\\")));
        }
    }

    @Test
    void javaNeverRunsTwice() throws Exception {
        AtomicInteger runs = new AtomicInteger();
        try (FakeGame server = FakeGame.start(dir.resolve("server"))) {
            server.handlers.put("java.execute", params -> {
                runs.incrementAndGet();
                assertTrue(params.getInt("timeoutMs") <= 5000);
                server.close();
                return Map.of();
            });
            assertTrue(call("execute_java", Map.of("code", "1", "timeoutMs", 5000)).startsWith("ERROR The server went away"));
            assertEquals(1, runs.get());
        }
    }

    private static void reply(FakeGame client, int delayMs, String... messages) {
        client.handlers.put("chat.send", params -> {
            long cursor = client.chat.cursor();
            CompletableFuture.delayedExecutor(delayMs, TimeUnit.MILLISECONDS).execute(() -> List.of(messages).forEach(client::say));
            return Map.of("cursor", cursor);
        });
    }

    @Test
    void chatReturnsTheReplyAndWhatIsUnread() throws Exception {
        try (FakeGame client = FakeGame.start(dir.resolve("client"))) {
            client.say("old");
            call("status", Map.of());
            reply(client, 200, "reply", "second line");
            client.say("before");
            String result = call("chat", Map.of("action", "send", "message", "/a"));
            assertTrue(result.contains("before") && result.contains("reply") && result.contains("second line"), result);
            assertFalse(result.contains("old"), result);

            // the reply to an action is often there before it's read
            client.say("early");
            result = call("chat", Map.of("action", "read"));
            assertTrue(result.contains("early") && !result.contains("reply"), result);
            assertTrue(call("chat", Map.of("action", "read")).endsWith("\"messages\":[]}"));
            assertTrue(call("chat", Map.of("action", "read", "since", 0)).contains("old"));
        }
    }

    @Test
    void chatDoesNotWaitLongForNoReply() throws Exception {
        try (FakeGame client = FakeGame.start(dir.resolve("client"))) {
            reply(client, 2000, "late");
            long start = System.nanoTime();
            assertTrue(call("chat", Map.of("action", "send", "message", "/menu")).endsWith("\"messages\":[]}"));
            assertTrue(System.nanoTime() - start < 1_500_000_000L);
            String result = call("chat", Map.of("action", "read", "timeoutMs", 10_000));
            assertTrue(result.contains("late"), result);
        }
    }

    @Test
    void chatWaitsForATextWithoutHidingOthers() throws Exception {
        try (FakeGame client = FakeGame.start(dir.resolve("client"))) {
            client.say("done");
            call("status", Map.of());
            reply(client, 0, "checking");
            later(() -> client.say("done"));
            String result = call("chat", Map.of("action", "send", "message", "/a", "waitFor", "done"));
            assertTrue(result.contains("checking") && result.contains("done") && !result.contains("timedOut"), result);

            reply(client, 0, "not allowed");
            result = call("chat", Map.of("action", "send", "message", "/a", "waitFor", "done", "timeoutMs", 200));
            assertTrue(result.contains("not allowed") && result.endsWith("\"timedOut\":true}"), result);
        }
    }

    @Test
    void chatIsShort() throws Exception {
        try (FakeGame client = FakeGame.start(dir.resolve("client"))) {
            call("status", Map.of());
            long start = client.chat.cursor();
            client.say("action_bar", "Mana 5");
            client.say("Hi");
            assertEquals("{\"cursor\":" + (start + 2) + ",\"messages\":[{\"kind\":\"action_bar\",\"text\":\"Mana 5\"},"
                    + "{\"kind\":\"system\",\"text\":\"Hi\"}]}", call("chat", Map.of("action", "read")));

            client.say("action_bar", "Mana 5");
            client.say("action_bar", "Mana 4");
            client.say("Hi");
            assertEquals("{\"cursor\":" + (start + 5) + ",\"messages\":[{\"kind\":\"action_bar\",\"text\":\"Mana 4\"},"
                    + "{\"kind\":\"system\",\"text\":\"Hi\"}],\"repeated\":1}", call("chat", Map.of("action", "read")));

            client.say("action_bar", "Mana 4");
            String result = call("chat", Map.of("action", "read", "waitFor", "Mana"));
            assertTrue(result.contains("Mana 4") && !result.contains("repeated"), result);
            result = call("chat", Map.of("action", "read", "since", start, "formatted", true));
            assertEquals(6, result.split("§a", -1).length - 1, result);
        }
    }

    @Test
    void cursorsCanBeStrings() throws Exception {
        try (FakeGame client = FakeGame.start(dir.resolve("client"))) {
            client.say("a");
            assertTrue(call("chat", Map.of("action", "read", "since", "" + client.chat.cursor())).endsWith("\"messages\":[]}"));
            assertTrue(call("chat", Map.of("action", "read", "since", "1a-2b")).startsWith("ERROR `1a-2b` isn't a cursor"));
        }
    }
}
