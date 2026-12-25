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

import groovy.json.JsonOutput
import io.typst.spigradle.YamlValue
import io.typst.spigradle.fetchHttpPostJson
import java.io.File
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.time.Duration

/**
 * The HTTP server that the mod `fabric-mcp` runs in the client.
 */
internal data class ClientBridge(val url: String, val token: String, val pid: Long) {
    /**
     * Calls a method of the mod.
     *
     * @return the result, or null if the mod refused the call, e.g. because the game is busy
     * @throws IOException if the game doesn't answer, or answers something else than JSON
     */
    fun call(method: String, params: Map<String, Any?> = emptyMap()): YamlValue? {
        val body = JsonOutput.toJson(mapOf("method" to method, "params" to params))
        val response = fetchHttpPostJson(URI("$url/rpc"), body, token, Duration.ofSeconds(15))
        val value = try {
            YamlValue.parseJson(response)
        } catch (e: RuntimeException) {
            throw IOException("Unexpected response of $url", e)
        }
        return value.get("result").takeIf { it.value != null }
    }

    companion object {
        private val LOOPBACK_HOSTS = setOf("127.0.0.1", "localhost", "[::1]")

        /**
         * The time that a file system may round the modification time of a file down by, 2 seconds on FAT.
         */
        private const val MODIFICATION_TIME_ERROR = 2000L

        /**
         * Finds the running client by the file that the mod writes to [gameDir] while the game runs.
         */
        fun find(gameDir: File): ClientBridge? {
            val file = gameDir.resolve("minecraft-mcp.json")
            val bridge = try {
                val value = YamlValue.parseJson(file.readText())
                ClientBridge(value.string("url"), value.string("token"), value.string("pid").toLong())
            } catch (_: Exception) {
                // the game deletes the file when it stops
                return null
            }
            return bridge.takeIf { isLoopback(it.url) && isWriter(it.pid, file) }
        }

        /**
         * Whether [url] is on this machine, the only place where the game may be; the token isn't sent anywhere else.
         */
        private fun isLoopback(url: String): Boolean {
            val uri = try {
                URI(url)
            } catch (_: URISyntaxException) {
                return false
            }
            return uri.scheme == "http" && uri.host in LOOPBACK_HOSTS
        }

        /**
         * Whether the process that wrote [file] is still running. A killed game leaves its file, and its pid may
         * belong to another program by now, which has started after the file was written.
         */
        private fun isWriter(pid: Long, file: File): Boolean =
            ProcessHandle.of(pid)
                .flatMap { it.info().startInstant() }
                .map { it.toEpochMilli() <= file.lastModified() + MODIFICATION_TIME_ERROR }
                .orElse(false)
    }
}
