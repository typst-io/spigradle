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

import io.typst.minecraftmcp.bridge.RpcException;
import io.typst.minecraftmcp.server.GameOffException.Reason;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.node.ObjectNode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GameTest {
    @TempDir
    Path dir;
    private Path discovery;
    private Game game;

    @BeforeEach
    void setUp() {
        discovery = dir.resolve("minecraft-mcp.json");
        game = new Game("server", dir);
    }

    private static ObjectNode params() {
        return Game.JSON.createObjectNode();
    }

    private void assertOff(Reason reason, String message) {
        GameOffException e = assertThrows(GameOffException.class, () -> game.call("test", params(), 300));
        assertEquals(reason, e.reason);
        assertTrue(e.getMessage().contains(message), e.getMessage());
    }

    @Test
    void answers() throws Exception {
        try (FakeGame agent = FakeGame.start(dir)) {
            agent.handlers.put("player.state", params -> Map.of("text", params.getString("text") + "!"));
            assertEquals("안녕!", game.call("player.state", params().put("text", "안녕"), 5000).path("text").asString(""));

            agent.handlers.put("player.state", params -> {
                throw new RpcException("No player is online");
            });
            ToolException e = assertThrows(ToolException.class, () -> game.call("player.state", params(), 5000));
            assertFalse(e instanceof GameOffException);
            assertEquals("No player is online", e.getMessage());
        }
    }

    @Test
    void missingFile() {
        assertOff(Reason.NOT_RUNNING, "The server isn't running");
    }

    @Test
    void deadProcess() throws Exception {
        // no process has this pid
        Files.writeString(discovery, "{\"url\": \"http://127.0.0.1:1\", \"token\": \"x\", \"pid\": 999999999}");
        assertOff(Reason.NOT_RUNNING, "`logs`");
        // a process that has started after the file was written isn't the game
        try (FakeGame ignored = FakeGame.start(dir)) {
            assertTrue(game.call("status", params(), 5000).path("ready").asBoolean(false));
            Files.setLastModifiedTime(discovery, FileTime.from(Instant.now().minusSeconds(86_400)));
            assertOff(Reason.NOT_RUNNING, "`logs`");
        }
    }

    @Test
    void refusedAndHungAndLost() throws Exception {
        try (FakeGame agent = FakeGame.start(dir)) {
            agent.handlers.put("status", params -> {
                Thread.sleep(2000);
                return Map.of();
            });
            GameOffException hung = assertThrows(GameOffException.class, () -> game.call("status", params(), 100));
            assertEquals(Reason.NO_ANSWER, hung.reason);

            agent.handlers.put("status", params -> {
                agent.close();
                return Map.of();
            });
            String content = Files.readString(discovery);
            GameOffException lost = assertThrows(GameOffException.class, () -> game.call("status", params(), 5000));
            assertEquals(Reason.LOST, lost.reason);

            while (Files.exists(discovery)) {
                // the agent is still closing
                Thread.sleep(10);
            }
            Files.writeString(discovery, content);
            assertOff(Reason.NOT_RUNNING, "accept connections");
        }
    }
}
