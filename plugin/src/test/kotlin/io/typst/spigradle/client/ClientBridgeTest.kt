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

package io.typst.spigradle.client

import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class ClientBridgeTest {
    @TempDir
    lateinit var dir: File

    @Test
    fun `client is found unless it's stopped`() {
        assertNull(ClientBridge.find(dir))

        val file = dir.resolve("minecraft-mcp.json")
        file.writeText("""{"url": "http://127.0.0.1:1", "token": "t", "pid": ${Long.MAX_VALUE}}""")
        assertNull(ClientBridge.find(dir))

        val process = ProcessHandle.current()
        file.writeText("""{"url": "http://127.0.0.1:1", "token": "t", "pid": ${process.pid()}}""")
        assertEquals(ClientBridge("http://127.0.0.1:1", "t", process.pid()), ClientBridge.find(dir))

        // the pid is reused by a program that started later
        file.setLastModified(process.info().startInstant().get().toEpochMilli() - 60_000)
        assertNull(ClientBridge.find(dir))

        file.writeText("")
        assertNull(ClientBridge.find(dir))
    }

    @Test
    fun `token is never sent to another machine`() {
        val pid = ProcessHandle.current().pid()
        fun find(url: String): ClientBridge? {
            dir.resolve("minecraft-mcp.json").writeText("{\"url\": \"$url\", \"token\": \"t\", \"pid\": $pid}")
            return ClientBridge.find(dir)
        }
        for (url in listOf("http://127.0.0.1:1", "http://localhost:1", "http://[::1]:1")) {
            assertEquals(url, find(url)?.url)
        }
        for (url in listOf(
            "http://192.168.0.2:1", "http://example.com", "http://127.0.0.1.example.com:1",
            "http://127.0.0.1@example.com:1", "file:///etc/passwd", "http://a b", "",
        )) {
            assertNull(find(url), url)
        }
    }

    @Test
    fun `redirect isn't followed`() {
        val tokens = mutableListOf<String?>()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/redirect/rpc") { exchange ->
            exchange.responseHeaders.add("Location", "/other")
            exchange.sendResponseHeaders(307, -1)
            exchange.close()
        }
        server.createContext("/other") { exchange ->
            tokens += exchange.requestHeaders.getFirst("Authorization")
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}"
            // the body of a redirect is empty
            assertFailsWith<IOException> { ClientBridge("$url/redirect", "t", 1).call("status") }
        } finally {
            server.stop(0)
        }
        assertEquals(emptyList(), tokens)
    }

    @Test
    fun `calls a method of the mod`() {
        val requests = mutableListOf<String>()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/rpc") { exchange ->
            val body = exchange.requestBody.reader().readText().replace(Regex("\\s"), "")
            requests += "${exchange.requestMethod} ${exchange.requestHeaders.getFirst("Authorization")} $body"
            val answer = if ("status" in body) """{"result": {"ready": true}}""" else """{"error": "It's in a world"}"""
            exchange.sendResponseHeaders(200, answer.length.toLong())
            exchange.responseBody.use { it.write(answer.toByteArray()) }
        }
        server.start()
        try {
            val bridge = ClientBridge("http://127.0.0.1:${server.address.port}", "t", 1)
            assertEquals(true, bridge.call("status")?.get("ready")?.value)
            assertNull(bridge.call("server.join", mapOf("address" to "localhost:25565")))
        } finally {
            server.stop(0)
        }
        assertEquals(
            listOf(
                """POST Bearer t {"method":"status","params":{}}""",
                """POST Bearer t {"method":"server.join","params":{"address":"localhost:25565"}}""",
            ),
            requests
        )
    }

    @Test
    fun `answer that isn't JSON is an IOException`() {
        val answers = listOf("", "<html>busy</html>", """{"result": {""")
        val remaining = ArrayDeque(answers)
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/rpc") { exchange ->
            val answer = remaining.removeFirst().toByteArray()
            exchange.sendResponseHeaders(200, if (answer.isEmpty()) -1 else answer.size.toLong())
            exchange.responseBody.use { it.write(answer) }
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}"
            answers.forEach {
                val exception = assertFailsWith<IOException>(it) { ClientBridge(url, "t", 1).call("status") }
                assertEquals("Unexpected response of $url", exception.message)
            }
        } finally {
            server.stop(0)
        }
    }
}
