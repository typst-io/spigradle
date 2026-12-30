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

import io.typst.spigradle.core.GameBridge
import io.typst.spigradle.core.YamlValue
import io.typst.spigradle.core.server.ServerAddress
import java.io.File
import java.io.IOException

/**
 * Decides when the client joins the server at [address].
 *
 * It joins only once for each time the server is started: a player who is kicked or leaves isn't brought back,
 * since that may be what is being tested.
 */
class ServerJoiner internal constructor(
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
    internal fun update(call: (String, Map<String, Any?>) -> YamlValue?, onJoin: () -> Unit): Boolean {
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

    companion object {
        /**
         * Joins [server] once both the game and the server are ready, and again whenever the server is restarted.
         * It only returns with an [InterruptedException].
         *
         * @param gameDir the game directory of the client, whether it already runs or not
         * @param onJoin is called when the client starts to join
         */
        fun keepJoined(gameDir: File, server: ServerAddress, onJoin: () -> Unit): Nothing {
            val joiner = ServerJoiner(server.toString(), server::isListening, server::isReady)
            while (true) {
                val bridge = GameBridge.find(gameDir)
                val inWorld = try {
                    bridge != null && joiner.update(bridge::call, onJoin)
                } catch (_: IOException) {
                    false // the game is starting or stopping
                }
                Thread.sleep(if (inWorld) 1000 else 250)
            }
        }
    }
}
