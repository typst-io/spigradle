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
import io.typst.minecraftmcp.bridge.BridgeServer;
import io.typst.minecraftmcp.bridge.Journal;
import io.typst.minecraftmcp.bridge.RpcException;
import io.typst.minecraftmcp.bridge.RpcHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(30)
class SnippetClientTest {
    @TempDir
    Path directory;
    private final ServerClasses classes = new ServerClasses(getClass().getClassLoader(), List::of);
    private final SnippetCompiler compiler = new SnippetCompiler(classes);
    // what the mod was told to do
    private final List<String> calls = new CopyOnWriteArrayList<>();
    private final Journal chat = new Journal(100);
    private volatile boolean isMenuOpen;
    private BridgeServer mod;

    @BeforeEach
    void setUp() throws IOException {
        start();
    }

    @AfterEach
    void tearDown() {
        mod.close();
        compiler.close();
    }

    private void start() throws IOException {
        RpcHandler record = params -> {
            calls.add(params.json().toString());
            return Map.of();
        };
        mod = BridgeServer.start(directory.resolve(BridgeServer.FILE_NAME), Map.of(
                "chat.send", params -> {
                    long cursor = chat.cursor();
                    say("reply to " + params.getString("message"));
                    isMenuOpen = params.getString("message").equals("/menu");
                    return Map.of("cursor", cursor);
                },
                "chat.read", params -> chat.read("messages", params.getLong("since", 0), params.getInt("limit", 50),
                        message -> message.get("text").getAsString().contains(params.getString("contains", ""))),
                "gui.read", params -> Map.of("open", isMenuOpen, "title", "Menu"),
                "gui.action", params -> {
                    if (!isMenuOpen) {
                        throw new RpcException("No screen is open");
                    }
                    return record.handle(params);
                },
                "input", record
        ));
    }

    private void say(String text) {
        JsonObject message = new JsonObject();
        message.addProperty("text", text);
        chat.add(message);
    }

    /**
     * Runs the code like the plugin does, and calls {@code tick} at each pause.
     */
    private String run(String code, Runnable tick) throws Throwable {
        SnippetClient client = new SnippetClient(new ClientConnection(directory));
        SnippetSteps steps = new SnippetSteps(compiler.compile(code, client));
        client.skipOldMessages();
        while (steps.run() != 0) {
            tick.run();
        }
        return JsonValues.of(steps.value()).toString();
    }

    private String run(String code) throws Throwable {
        return run(code, () -> {
        });
    }

    @Test
    void playsAScenario() throws Throwable {
        assertEquals("[\"Menu\",true]", run("""
                var log = new ArrayList<Object>();
                client.chat("/menu");
                while (!client.hasScreen()) wait(1);
                log.add(client.gui().get("title"));
                for (int slot : new int[]{1, 2}) {
                    client.click(slot);
                    wait(1);
                }
                log.add(client.gui().get("open"));
                return log;"""));
        assertEquals(List.of("{\"slot\":1,\"action\":\"click\",\"waits\":false}",
                "{\"slot\":2,\"action\":\"click\",\"waits\":false}"), calls);
    }

    @Test
    void pressesKeys() throws Throwable {
        run("""
                record Keys(String name) {
                    void press() { client.press(name, "sneak"); }
                }
                client.lookAt(new Location(null, 1, 2, 3));
                client.hotbar(2);
                new Keys("use").press();
                client.release();""");
        assertEquals(List.of("{\"lookAt\":{\"x\":1.0,\"y\":2.0,\"z\":3.0},\"mode\":\"hold\",\"waits\":false}",
                "{\"hotbar\":2,\"mode\":\"hold\",\"waits\":false}",
                "{\"keys\":[\"use\",\"sneak\"],\"mode\":\"press\",\"waits\":false}",
                "{\"keys\":[],\"mode\":\"release\",\"waits\":false}"), calls);
    }

    @Test
    void readsTheMessagesSinceTheLastCommand() throws Throwable {
        say("old");
        assertEquals("[[\"new\"],[\"reply to /a\"],[\"reply to /b\",\"done\"],false]", run("""
                var log = new ArrayList<Object>();
                while (!client.hasMessage("new")) wait(1);
                log.add(client.messages());
                client.chat("/a");
                log.add(client.messages());
                client.chat("/b");
                while (!client.hasMessage("done")) wait(1);
                log.add(client.messages());
                log.add(client.hasMessage("old"));
                return log;""", () -> say(isEmpty("reply to /b") ? "new" : "done")));
    }

    private boolean isEmpty(String contains) {
        return chat.read("messages", 0, 1, message -> message.get("text").getAsString().contains(contains))
                .getAsJsonArray("messages").isEmpty();
    }

    @Test
    void aPauseLeavesTheClientTimeAfterSlowCalls() {
        SnippetClient client = new SnippetClient(new ClientConnection(directory));
        long tick = TimeUnit.MILLISECONDS.toNanos(50);
        long before = System.nanoTime();
        client.gui();
        long after = System.nanoTime();
        long lateStart = before - 2 * tick;
        long end = client.endOfPause(lateStart, 2);
        assertTrue(end >= before + 2 * tick && end <= after + 2 * tick);
        assertTrue(client.endOfPause(lateStart, 1000) <= after + 3 * tick);
        // no call since then
        assertEquals(after, client.endOfPause(after, 2));
    }

    @Test
    void anErrorHasTheLineOfTheCode() {
        Throwable thrown = assertThrows(IllegalStateException.class, () -> run("int slot = 3;\nclient.click(slot);"));
        assertEquals("""
                java.lang.IllegalStateException: No screen is open
                  at line 2 of the code""", classes.describe(thrown));
        assertTrue(assertThrows(RpcException.class, () -> run("client.nope();")).getMessage().contains("nope()"));
    }

    @Test
    void theClientCanStartWhileTheCodeWaits() throws Throwable {
        mod.close();
        assertTrue(assertThrows(IllegalStateException.class, () -> run("client.hasScreen()")).getMessage()
                .startsWith("The client isn't running"));
        assertEquals("[\"hi\"]", run("""
                wait(1);
                return client.messages();""", () -> {
            try {
                start();
            } catch (IOException e) {
                throw new AssertionError(e);
            }
            say("hi");
        }));
    }

    @Test
    void theClientCanRestartBetweenTwoCalls() throws Throwable {
        assertEquals("[false,\"The client isn't running, or is still starting\",true]", run("""
                var log = new ArrayList<Object>();
                log.add(client.hasScreen());
                wait(1);
                try { client.hasScreen(); } catch (IllegalStateException e) { log.add(e.getMessage()); }
                wait(1);
                log.add(client.hasScreen());
                return log;""", new Runnable() {
            private boolean isStopped;

            @Override
            public void run() {
                try {
                    if (isStopped) {
                        start();
                        isMenuOpen = true;
                    } else {
                        mod.close();
                        isStopped = true;
                    }
                } catch (IOException e) {
                    throw new AssertionError(e);
                }
            }
        }));
    }

    @Test
    void aKilledClientIsNoticed() throws Throwable {
        Path discovery = directory.resolve(BridgeServer.FILE_NAME);
        Files.writeString(discovery, Files.readString(discovery).replaceAll("\"pid\":\\d+", "\"pid\":" + Integer.MAX_VALUE));
        assertEquals("The client was killed or has crashed",
                assertThrows(IllegalStateException.class, () -> run("client.gui()")).getMessage());
        assertTrue(assertThrows(IllegalStateException.class, () -> new SnippetClient(new ClientConnection(null)).gui()).getMessage()
                .contains("too old"));
    }
}
