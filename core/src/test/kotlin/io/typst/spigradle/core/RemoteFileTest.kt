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

package io.typst.spigradle.core

import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.net.InetSocketAddress
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RemoteFileTest {
    @TempDir
    lateinit var dir: Path

    /**
     * Drops the first [drops] connections in the middle of the body, then responds with "content".
     */
    private fun withServer(drops: Int, test: (url: URI, requests: AtomicInteger) -> Unit) {
        val requests = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/file") { exchange ->
            val body = "content".toByteArray()
            val dropped = requests.incrementAndGet() <= drops
            exchange.sendResponseHeaders(200, body.size.toLong() + if (dropped) 1 else 0)
            exchange.responseBody.write(body)
            exchange.responseBody.flush()
            exchange.close()
        }
        server.start()
        try {
            test(URI("http://127.0.0.1:${server.address.port}/file"), requests)
        } finally {
            server.stop(0)
        }
    }

    // https://github.com/typst-io/spigradle/issues/122
    @Test
    fun `is downloaded only when the file matches the checksum`() {
        val target = dir.resolve("paper.jar")
        val url = URI("https://example.com/paper.jar")
        Files.writeString(target, "paper build 130")
        val checksum = digestOf(target, "SHA-256")

        assertTrue(RemoteFile(url, target, checksum.uppercase(), "SHA-256").isDownloaded())
        assertFalse(RemoteFile(url, target, "sha-131", "SHA-256").isDownloaded())
        assertTrue(RemoteFile(url, target, null, "SHA-256").isDownloaded())
        Files.delete(target)
        assertFalse(RemoteFile(url, target, checksum, "SHA-256").isDownloaded())
        assertFalse(RemoteFile(url, target, null, "SHA-256").isDownloaded())
    }

    @Test
    fun `downloads again when the connection is dropped`() = withServer(drops = 2) { url, requests ->
        val target = dir.resolve("file")

        RemoteFile(url, target, null, "SHA-1").download()

        assertEquals("content", Files.readString(target))
        assertEquals(3, requests.get())
    }

    @Test
    fun `gives up when the connection keeps being dropped`() = withServer(drops = 3) { url, requests ->
        val target = dir.resolve("file")

        val exception = assertFailsWith<IOException> { RemoteFile(url, target, null, "SHA-1").download() }

        assertContains(exception.message.orEmpty(), url.toString())
        assertFalse(Files.exists(target))
        assertEquals(3, requests.get())
    }

    private fun withStatuses(vararg statuses: Int, test: (url: URI, requests: AtomicInteger) -> Unit) {
        val requests = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/file") { exchange ->
            exchange.sendResponseHeaders(statuses[requests.getAndIncrement()], -1)
            exchange.close()
        }
        server.start()
        try {
            test(URI("http://127.0.0.1:${server.address.port}/file"), requests)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `downloads again when the server is busy`() = withStatuses(503, 429, 200) { url, requests ->
        val target = dir.resolve("file")

        RemoteFile(url, target, null, "SHA-1").download(backoff = Duration.ofMillis(1))

        assertTrue(Files.exists(target))
        assertEquals(3, requests.get())
    }

    @Test
    fun `gives up when the server stays busy`() = withStatuses(503, 503, 503) { url, requests ->
        val exception = assertFailsWith<IllegalStateException> {
            RemoteFile(url, dir.resolve("file"), null, "SHA-1").download(backoff = Duration.ofMillis(1))
        }

        assertContains(exception.message.orEmpty(), "503")
        assertEquals(3, requests.get())
    }

    @Test
    fun `doesn't download again when the server refuses`() = withStatuses(404) { url, requests ->
        assertFailsWith<IllegalStateException> { RemoteFile(url, dir.resolve("file"), null, "SHA-1").download() }

        assertEquals(1, requests.get())
    }

    @Test
    fun `doesn't download again when the checksum mismatches`() = withServer(drops = 0) { url, requests ->
        assertFailsWith<IllegalStateException> { RemoteFile(url, dir.resolve("file"), "aa", "SHA-1").download() }

        assertEquals(1, requests.get())
    }
}
