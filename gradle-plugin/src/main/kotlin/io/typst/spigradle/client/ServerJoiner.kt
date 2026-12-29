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

import io.typst.spigradle.YamlValue

/**
 * Decides when the client joins the debug server at [address].
 *
 * It joins only once for each time the server is started: a player who is kicked or leaves isn't brought back,
 * since that may be what is being tested.
 */
internal class ServerJoiner(
    private val address: String,
    private val isListening: () -> Boolean,
    private val isReady: () -> Boolean,
) {
    private var isWaiting = true

    /**
     * Joins the server if it's the time to do so.
     *
     * @param call calls a method of the mod `scenario-fabric`, and returns null if it's refused
     * @param onJoin is called when the client starts to join
     * @return whether the player is in a world
     */
    fun update(call: (String, Map<String, Any?>) -> YamlValue?, onJoin: () -> Unit): Boolean {
        val status = call("status", emptyMap()) ?: return false
        if (status.get("inWorld").value == true) {
            isWaiting = false
            return true
        }
        if (!isListening()) {
            isWaiting = true
            return false
        }
        // the title screen replaces any other screen when the game has loaded, so joining before it is undone
        if (!isWaiting || status.get("ready").value != true || !isReady()) return false
        // it's refused while the player joins another server
        if (call("server.join", mapOf("address" to address)) != null) {
            isWaiting = false
            onJoin()
        }
        return false
    }
}
