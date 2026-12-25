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

import org.junit.jupiter.api.io.TempDir
import java.io.DataInputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DebugServerTest {
    @TempDir
    lateinit var dir: File

    @Test
    fun `address is found from the options, the properties and the default in order`() {
        assertEquals("localhost:25565", DebugServerAddress.find(dir, listOf("nogui")).toString())

        dir.resolve("server.properties").writeText("server-ip=\nserver-port=25570\n")
        assertEquals("localhost:25570", DebugServerAddress.find(dir, listOf("nogui")).toString())
        assertEquals("localhost:25571", DebugServerAddress.find(dir, listOf("--port", "25571")).toString())
        assertEquals("localhost:25572", DebugServerAddress.find(dir, listOf("--server-port=25572")).toString())

        dir.resolve("server.properties").writeText("server-ip=127.0.0.2\n")
        assertEquals("127.0.0.2:25565", DebugServerAddress.find(dir, emptyList()).toString())
    }

    @Test
    fun `address can be connected to whatever the server binds to`() {
        fun find(vararg args: String) = DebugServerAddress.find(dir, args.toList()).toString()
        assertEquals("localhost:25565", find("--host", "0.0.0.0"))
        assertEquals("localhost:25565", find("--host", "::"))
        assertEquals("[::1]:25566", find("--host", "::1", "--port", "25566"))
        assertEquals("[::1]:25565", find("--host", "[::1]"))
        for (port in listOf("0", "-1", "65536", "x")) {
            assertEquals("localhost:25565", find("--port", port))
        }
    }

    private fun <A> withServer(respond: (DataInputStream, java.io.OutputStream) -> Unit, f: (DebugServerAddress) -> A): A =
        ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { server ->
            thread(isDaemon = true) {
                try {
                    while (true) {
                        server.accept().use { respond(DataInputStream(it.getInputStream()), it.getOutputStream()) }
                    }
                } catch (_: Exception) {
                    // closed
                }
            }
            f(DebugServerAddress("localhost", server.localPort))
        }

    @Test
    fun `server is ready when it answers the status request`() {
        val requests = mutableListOf<List<Int>>()
        val ready = withServer({ input, output ->
            // the handshake and the status request
            repeat(2) {
                requests += List(input.readUnsignedByte()) { input.readUnsignedByte() }
            }
            output.write(byteArrayOf(3, 0, 1, '{'.code.toByte()))
            output.flush()
        }) { it.isReady() }

        assertTrue(ready)
        val (handshake, status) = requests
        assertEquals(listOf(0, 0xFF, 0xFF, 0xFF, 0xFF, 0x0F, 9) + "localhost".map { it.code }, handshake.dropLast(3))
        assertEquals(1, handshake.last())
        assertEquals(listOf(0), status)
    }

    @Test
    fun `program of another protocol isn't ready`() {
        withServer({ input, output ->
            // closing the connection with unread bytes could drop the answer
            repeat(2) { input.readNBytes(input.readUnsignedByte()) }
            output.write("HTTP/1.1 400 Bad Request\r\n".toByteArray())
            output.flush()
        }) { assertFalse(it.isReady()) }
    }

    @Test
    fun `starting server listens but isn't ready`() {
        withServer({ _, _ -> }) {
            assertTrue(it.isListening())
            assertFalse(it.isReady())
        }
    }

    @Test
    fun `stopped server neither listens nor is ready`() {
        val port = ServerSocket(0).use { it.localPort }
        val address = DebugServerAddress("localhost", port)
        assertFalse(address.isListening())
        assertFalse(address.isReady())
    }
}
