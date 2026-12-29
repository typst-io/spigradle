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

package io.typst.scenario.standalone

import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.Duration
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GameProcessTest {
    @TempDir
    lateinit var dir: File
    private val game by lazy { GameProcess("server", dir.resolve("server")) }

    @AfterTest
    fun stop() {
        game.stop()
        GameProcess.deleteFolder(dir)
    }

    // it answers like a game: `ready` from the second call on, and it ends when it's told to
    private fun start(body: String = "Thread.sleep(60_000);"): ProcessHandle {
        val source = dir.resolve("Game.java")
        source.writeText(
            """
            import com.sun.net.httpserver.*;
            import java.net.*;
            import java.nio.file.*;
            public class Game {
                static int calls;
                static void answer() throws Exception {
                    var http = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
                    http.createContext("/rpc", exchange -> {
                        if (new String(exchange.getRequestBody().readAllBytes()).contains("command.run")) {
                            try { Files.writeString(Path.of("saved.txt"), "world"); } finally { Runtime.getRuntime().halt(0); }
                        }
                        byte[] bytes = ("{\"result\": {\"ready\": " + (++calls > 1) + ", \"port\": 1234}}").getBytes();
                        exchange.sendResponseHeaders(200, bytes.length);
                        exchange.getResponseBody().write(bytes);
                        exchange.close();
                    });
                    http.start();
                    Files.writeString(Path.of("scenario.json"), "{\"url\": \"http://127.0.0.1:" + http.getAddress().getPort()
                            + "\", \"token\": \"t\", \"pid\": " + ProcessHandle.current().pid() + "}");
                }
                public static void main(String[] args) throws Exception {
                    System.out.println("hello " + System.getenv("GREETING"));
                    $body
                }
            }
            """.trimIndent()
        )
        return game.start(listOf(Games.java(isDetached = true), source.path), mapOf("GREETING" to "world"), "a")
    }

    @Test
    fun `running game is found again`() {
        assertNull(game.find())
        assertFalse(game.stop())
        val process = start()

        val again = GameProcess("server", game.dir)
        assertEquals(process, again.find())
        assertTrue(again.isStartedWith("a"))
        assertFalse(again.isStartedWith("b"))

        assertTrue(again.stop())
        assertFalse(process.isAlive)
        assertNull(game.find())
        assertFalse(game.isStartedWith("a"))
    }

    @Test
    fun `game is ready when it says so, and saves before it stops`() {
        val process = start("answer(); Thread.sleep(60_000);")
        val bridge = game.awaitReady(process, Duration.ofSeconds(30))
        assertEquals(1234, bridge.call("status")?.get("port")?.value)
        assertContains(game.output.readText(), "hello world")

        assertTrue(game.stop { it.call("command.run") })
        assertEquals("world", game.dir.resolve("saved.txt").readText())
    }

    @Test
    fun `game that can't start is told with what it has printed`() {
        val stopped = assertFailsWith<SetupException> { game.awaitReady(start("System.out.println(\"port in use\"); System.exit(1);")) }
        assertContains(stopped.message.orEmpty(), "The server has stopped while it was starting")
        assertContains(stopped.message.orEmpty(), "port in use")

        val hanging = assertFailsWith<SetupException> { game.awaitReady(start(), Duration.ofSeconds(1)) }
        assertContains(hanging.message.orEmpty(), "didn't start within 1 s")
    }
}
