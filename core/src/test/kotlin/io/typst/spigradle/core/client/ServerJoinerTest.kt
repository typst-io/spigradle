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

package io.typst.spigradle.core.client

import io.typst.spigradle.core.YamlValue
import kotlin.test.Test
import kotlin.test.assertEquals

class ServerJoinerTest {
    private var isLoaded = false
    private var inWorld = false
    private var isBusy = false
    private var isListening = false
    private var isReady = false
    private val joined = mutableListOf<Any?>()
    private val joiner = ServerJoiner("localhost:25565", { isListening }, { isReady })

    private fun call(method: String, params: Map<String, Any?>): YamlValue? = when (method) {
        "status" -> YamlValue(mapOf("ready" to isLoaded, "inWorld" to inWorld))
        "server.join" -> if (isBusy) null else {
            YamlValue(emptyMap<String, Any>()).also { joined += params["address"] }
        }

        else -> null
    }

    private fun update() = joiner.update(::call) {}

    private fun startServer() {
        isListening = true
        isReady = true
    }

    private fun stopServer() {
        isListening = false
        isReady = false
    }

    @Test
    fun `joins when both the game and the server are ready`() {
        startServer()
        update() // the game is still loading
        isLoaded = true
        isReady = false
        update() // the server is still starting
        assertEquals(emptyList(), joined)

        isReady = true
        update()
        assertEquals(listOf<Any?>("localhost:25565"), joined)
    }

    @Test
    fun `joins again only after the server is restarted`() {
        startServer()
        isLoaded = true
        update()
        inWorld = true
        update()

        // kicked
        inWorld = false
        repeat(3) { update() }
        assertEquals(1, joined.size)

        stopServer()
        update()
        startServer()
        repeat(3) { update() }
        assertEquals(2, joined.size)
    }

    @Test
    fun `doesn't retry when the server refuses the client`() {
        startServer()
        isLoaded = true
        repeat(3) { update() }
        assertEquals(1, joined.size)
    }

    @Test
    fun `tries again when the game is busy`() {
        startServer()
        isLoaded = true
        isBusy = true
        update()
        isBusy = false
        update()
        assertEquals(1, joined.size)
    }

    @Test
    fun `leaves the player who joined another world alone`() {
        isLoaded = true
        inWorld = true
        update()
        startServer()
        update()
        inWorld = false
        update()
        assertEquals(emptyList(), joined)
    }
}
