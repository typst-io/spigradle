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

import com.google.gson.JsonParser;
import io.modelcontextprotocol.client.transport.ServerParameters;
import io.modelcontextprotocol.modern.McpSchema.CallToolRequest;
import io.modelcontextprotocol.modern.McpSchema.CallToolResult;
import io.modelcontextprotocol.modern.McpSchema.ImageContent;
import io.modelcontextprotocol.modern.McpSchema.TextContent;
import io.modelcontextprotocol.modern.McpSchema.Tool;
import io.modelcontextprotocol.modern.client.McpClient;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.client.transport.StdioMcpClientTransport;
import io.modelcontextprotocol.modern.server.McpSyncResponse;
import io.typst.minecraftmcp.bridge.RpcException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs the shadow jar like an AI tool does.
 */
// in another thread, since nothing else ends a read from a server that doesn't answer
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class McpServerTest {
    private static final List<String> TOOLS = List.of(
            "status", "logs", "run_command", "execute_java", "events",
            "screenshot", "gui_read", "gui_action", "chat", "input", "player_state");
    private static final String VERSION = "2026-07-28";
    // every request has it, since there is no handshake
    private static final String META = "\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\"" + VERSION + "\","
            + "\"io.modelcontextprotocol/clientInfo\":{\"name\":\"test\",\"version\":\"1\"},"
            + "\"io.modelcontextprotocol/clientCapabilities\":{}}";
    private static final String JAVA = Path.of(System.getProperty("java.home"), "bin", "java").toString();

    @TempDir
    Path root;
    private Path dir;
    private List<String> command;
    private Process process;
    private Writer stdin;
    private BufferedReader stdout;

    @BeforeEach
    void setUp() throws IOException {
        // spaces and Korean, since the paths are arguments
        dir = Files.createDirectories(root.resolve("디버그 폴더"));
        Files.writeString(dir.resolve("더.md"), "이렇게 켜세요.");
        command = List.of(JAVA, "-jar", System.getProperty("mcp-server.jar"), "--server", dir.resolve("server").toString(),
                "--client", dir.resolve("client").toString(), "--instructions", dir.resolve("더.md").toString());
    }

    @AfterEach
    void tearDown() throws InterruptedException {
        if (process != null) {
            // Windows can't delete its files before
            process.destroyForcibly().waitFor();
        }
    }

    private void start() throws IOException {
        process = new ProcessBuilder(command)
                .redirectError(dir.resolve("stderr.txt").toFile())
                .start();
        stdin = process.outputWriter(StandardCharsets.UTF_8);
        stdout = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
    }

    private void send(String message) throws IOException {
        stdin.write("{\"jsonrpc\":\"2.0\"," + message + "}\n");
        stdin.flush();
    }

    private JsonNode receive(int id) throws IOException {
        JsonNode message = Game.JSON.readTree(stdout.readLine());
        assertEquals("2.0", message.path("jsonrpc").asString(""));
        assertEquals(id, message.path("id").asInt(-1), message.toString());
        return message;
    }

    private JsonNode call(int id, String tool, String args) throws IOException {
        send("\"id\":" + id + ",\"method\":\"tools/call\",\"params\":{\"name\":\"" + tool + "\",\"arguments\":" + args + "," + META + "}");
        return receive(id).path("result");
    }

    private void discover() throws IOException {
        send("\"id\":0,\"method\":\"server/discover\",\"params\":{" + META + "}");
        JsonNode result = receive(0).path("result");
        assertEquals(VERSION, result.path("supportedVersions").path(0).asString(""));
        assertTrue(result.path("instructions").asString("").contains("`status`"));
        assertTrue(result.path("instructions").asString("").endsWith("\n\n이렇게 켜세요."));
        assertTrue(result.path("capabilities").has("tools"));
    }

    private void assertExits() throws Exception {
        stdin.close();
        assertNull(stdout.readLine());
        assertTrue(process.waitFor(5, TimeUnit.SECONDS));
        assertEquals(0, process.exitValue());
        assertEquals("", Files.readString(dir.resolve("stderr.txt")));
    }

    @Test
    void rawProtocol() throws Exception {
        start();
        // the older versions aren't supported
        send("\"id\":9,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{},"
                + "\"clientInfo\":{\"name\":\"test\",\"version\":\"1\"}}");
        assertEquals(-32022, receive(9).path("error").path("code").asInt(0));
        discover();

        send("\"id\":1,\"method\":\"tools/list\",\"params\":{" + META + "}");
        JsonNode list = receive(1).path("result");
        assertEquals(TOOLS, list.path("tools").valueStream().map(tool -> tool.path("name").asString("")).toList());
        // it's in the context of the model all the time
        int size = list.toString().length();
        assertTrue(size < 10_000, size + " characters");

        // both games are off
        JsonNode status = call(2, "status", "{}");
        assertFalse(status.path("isError").asBoolean(false));
        JsonNode games = Game.JSON.readTree(status.path("content").path(0).path("text").asString(""));
        assertFalse(games.path("server").path("connected").asBoolean(true));
        assertTrue(games.path("client").path("reason").asString("").contains("The client isn't running"));
        assertEquals(dir.resolve("server/logs/latest.log").toString(), games.path("server").path("log").asString(""));
        assertEquals(GameLog.START, games.path("server").path("logCursor").asString(""));

        JsonNode off = call(3, "gui_read", "{}");
        assertTrue(off.path("isError").asBoolean(false));
        assertTrue(off.path("content").path(0).path("text").asString("").contains("The client isn't running"));

        // a client that quits doesn't wait for a call
        send("\"id\":4,\"method\":\"tools/call\",\"params\":{\"name\":\"execute_java\",\"arguments\":{\"code\":\"true\"}," + META + "}");
        // nor do the other calls
        assertFalse(call(5, "status", "{}").path("isError").asBoolean(false));
        assertExits();
    }

    @Test
    void cancelledJavaIsCancelledInTheGame() throws Exception {
        start();
        try (FakeGame server = FakeGame.start(dir.resolve("server"))) {
            BlockingQueue<String> started = new LinkedBlockingQueue<>();
            BlockingQueue<String> cancelled = new LinkedBlockingQueue<>();
            server.handlers.put("java.execute", params -> {
                started.add(params.getString("id", ""));
                // like the plugin, it doesn't notice that the MCP server is gone
                Thread.sleep(20_000);
                return Map.of();
            });
            server.handlers.put("java.cancel", params -> {
                cancelled.add(params.getString("id"));
                return Map.of();
            });
            for (int request = 1; request <= 2; request++) {
                send("\"id\":" + request + ",\"method\":\"tools/call\",\"params\":{\"name\":\"execute_java\","
                        + "\"arguments\":{\"code\":\"wait(100)\"}," + META + "}");
            }
            String first = started.poll(10, TimeUnit.SECONDS);
            String second = started.poll(10, TimeUnit.SECONDS);
            assertNotEquals(first, second);

            send("\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":1}");
            String id = cancelled.poll(5, TimeUnit.SECONDS);
            assertTrue(id != null && (id.equals(first) || id.equals(second)), id);
            // only this one
            assertNull(cancelled.poll(300, TimeUnit.MILLISECONDS));
            // a cancelled request has no answer, so the next one is of this request
            assertFalse(call(3, "status", "{}").path("isError").asBoolean(false));

            // a game that can't cancel it doesn't matter
            server.handlers.put("java.cancel", params -> {
                cancelled.add(params.getString("id"));
                throw new RpcException("Unknown method: java.cancel");
            });
            send("\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":2}");
            assertEquals(id.equals(first) ? second : first, cancelled.poll(5, TimeUnit.SECONDS));
            assertFalse(call(4, "status", "{}").path("isError").asBoolean(false));
            assertExits();
        }
    }

    private static String text(CallToolResult result) {
        return ((TextContent) result.content().get(0)).text();
    }

    private static JsonNode json(McpSyncClient mcp, String tool, Map<String, Object> args) {
        CallToolResult result = mcp.tool(tool).arguments(args).call();
        assertFalse(Boolean.TRUE.equals(result.isError()), () -> text(result));
        return Game.JSON.readTree(text(result));
    }

    private static String error(McpSyncClient mcp, String tool, Map<String, Object> args) {
        CallToolResult result = mcp.tool(tool).arguments(args).call();
        assertEquals(true, result.isError(), () -> text(result));
        return text(result);
    }

    @Test
    void everyToolWithTheClientOfTheSdk() throws Exception {
        Path log = dir.resolve("server/logs/latest.log");
        Files.createDirectories(log.getParent());
        Files.writeString(log, """
                [12:00:00] [main/INFO]: 서버 시작
                [12:00:01] [main/WARN]: 느립니다
                """);
        try (StdioMcpClientTransport transport = StdioMcpClientTransport.builder(
                ServerParameters.builder(JAVA).args(command.subList(1, command.size())).build()).start();
             FakeGame server = FakeGame.start(dir.resolve("server"));
             FakeGame client = FakeGame.start(dir.resolve("client"))) {
            McpSyncClient mcp = McpClient.sync(transport).build();
            assertTrue(mcp.discover().instructions().lines().count() <= 25);
            assertEquals(TOOLS, mcp.listTools().list().tools().stream().map(Tool::name).toList());

            JsonNode status = json(mcp, "status", Map.of());
            assertTrue(status.path("server").path("connected").asBoolean(false));
            assertTrue(status.path("client").path("inWorld").asBoolean(false));

            JsonNode logs = json(mcp, "logs", Map.of("level", "WARN"));
            assertEquals("[\"[12:00:01] [main/WARN]: 느립니다\"]", logs.path("entries").toString());
            assertEquals(status.path("server").path("logCursor"), logs.path("cursor"));
            logs = json(mcp, "logs", Map.of("limit", 1));
            assertEquals(1, logs.path("omitted").asInt(0));
            assertTrue(json(mcp, "logs", Map.of("contains", "없음")).path("entries").isEmpty());
            assertTrue(error(mcp, "logs", Map.of("source", "client")).contains("no log yet"));

            assertEquals("time set 0", json(mcp, "run_command", Map.of("command", "time set 0"))
                    .path("output").path(0).asString(""));
            assertEquals("cannot find symbol: x", error(mcp, "execute_java", Map.of("code", "x")));

            String type = "org.bukkit.event.block.BlockBreakEvent";
            assertEquals(type, json(mcp, "events", Map.of("action", "watch", "type", type)).path("type").asString(""));
            server.fire(type, "STONE");
            JsonNode events = json(mcp, "events", Map.of("action", "read", "limit", 5));
            assertEquals("STONE", events.path("events").path(0).path("block").asString(""));
            assertTrue(json(mcp, "events", Map.of("action", "read", "since", events.path("cursor").asString("")))
                    .path("events").isEmpty());
            assertTrue(json(mcp, "events", Map.of("action", "unwatch")).path("watching").isEmpty());

            CallToolResult image = mcp.tool("screenshot").arguments(Map.of()).call();
            assertEquals(FakeGame.PNG, ((ImageContent) image.content().get(0)).data());
            assertEquals(1, image.content().size());
            image = mcp.tool("screenshot").arguments(Map.of("waitForScreen", true)).call();
            assertEquals("No screen was opened within 3000 ms.", ((TextContent) image.content().get(1)).text());

            client.say("before");
            JsonNode replies = json(mcp, "chat", Map.of("action", "send", "message", "안녕 🎉"));
            assertEquals(1, replies.path("messages").size());
            assertEquals("안녕 🎉", replies.path("messages").path(0).path("text").asString(""));
            assertTrue(json(mcp, "chat", Map.of("action", "read", "since", replies.path("cursor").asString("")))
                    .path("messages").isEmpty());
            assertEquals("before", json(mcp, "chat", Map.of("action", "read"))
                    .path("messages").path(0).path("text").asString(""));
            assertEquals(1, json(mcp, "chat", Map.of("action", "read", "since", 0, "limit", 1)).path("messages").size());

            assertFalse(json(mcp, "gui_read", Map.of()).path("open").asBoolean(true));
            for (String args : List.of(
                    "{\"action\":\"click_widget\",\"widget\":\"Done\"}", "{\"action\":\"swap\",\"slot\":3,\"hotbar\":40}")) {
                assertEquals(args, json(mcp, "gui_action", toMap(args)).toString());
            }
            String input = "{\"keys\":[\"forward\",\"jump\"],\"lookAt\":{\"x\":1.5,\"y\":64,\"z\":-3}}";
            assertEquals(Game.JSON.readTree(input), json(mcp, "input", toMap(input)));
            assertEquals("{}", json(mcp, "player_state", Map.of()).toString());

            // the schemas are checked
            assertTrue(error(mcp, "input", Map.of("keys", List.of("fly"))).contains("keys"));
            assertTrue(error(mcp, "execute_java", Map.of("code", "1", "timeout", 1)).contains("timeout"));
            assertTrue(error(mcp, "run_command", Map.of()).contains("command"));
        }
    }

    @Test
    void wrongArgumentsShowTheUsage() throws Exception {
        for (List<String> args : List.of(List.<String>of(), List.of("--server", "a"),
                List.of("--server", "a", "--client", "b", "--nope", "c"), List.of("--server", "a", "--client", "b", "c"))) {
            Process wrong = new ProcessBuilder(Stream.concat(command.subList(0, 3).stream(), args.stream()).toList()).start();
            wrong.getOutputStream().close();
            String error = new String(wrong.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(error.startsWith("Usage: "), error);
            assertEquals(1, wrong.waitFor());
        }
    }

    @Test
    void stopWaitsForTheProcess() throws Exception {
        // stands in for the server: it runs until it's destroyed
        start();
        try (FakeGame server = FakeGame.start(dir.resolve("server"))) {
            Path discovery = dir.resolve("server/minecraft-mcp.json");
            var json = JsonParser.parseString(Files.readString(discovery)).getAsJsonObject();
            json.addProperty("pid", process.pid());
            Files.writeString(discovery, json.toString());
            server.handlers.put("command.run", params -> {
                new Thread(() -> {
                    try {
                        Thread.sleep(700);
                    } catch (InterruptedException ignored) {
                        // stops at once
                    }
                    process.destroy();
                }).start();
                server.close();
                return Map.of();
            });
            var response = new Tools(new Game("server", dir.resolve("server")), new Game("client", dir.resolve("client"))).find(null, "run_command").handler().call(null,
                    CallToolRequest.builder("run_command").arguments(Map.of("command", "stop")).build());
            CallToolResult result = (CallToolResult) ((McpSyncResponse.Result<?>) response).result();
            assertEquals("{\"success\":true,\"stopped\":true}", text(result));
            assertFalse(ProcessHandle.of(process.pid()).map(ProcessHandle::isAlive).orElse(false));
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> toMap(String json) {
        return Game.JSON.readValue(json, Map.class);
    }
}
