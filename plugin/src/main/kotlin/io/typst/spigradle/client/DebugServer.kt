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

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Properties

/**
 * The address that a client on this machine joins the debug server with.
 */
internal data class DebugServerAddress(val host: String, val port: Int) {
    // an IPv6 address has colons too
    override fun toString(): String = if (':' in host) "[$host]:$port" else "$host:$port"

    /**
     * Whether something listens on the address; the server listens long before players can join it.
     */
    fun isListening(): Boolean = try {
        connect().close()
        true
    } catch (_: IOException) {
        false
    }

    /**
     * Whether players can join: the server answers the status request only after it's started.
     *
     * See: [Server List Ping](https://minecraft.wiki/w/Java_Edition_protocol/Server_List_Ping)
     */
    fun isReady(): Boolean = try {
        connect().use { socket ->
            socket.soTimeout = 2000
            val out = DataOutputStream(socket.getOutputStream())
            out.writePacket {
                writeVarInt(0) // handshake
                writeVarInt(-1) // protocol version: unknown
                val hostBytes = host.toByteArray()
                writeVarInt(hostBytes.size)
                write(hostBytes)
                writeShort(port)
                writeVarInt(1) // next state: status
            }
            out.writePacket { writeVarInt(0) } // status request
            val input = DataInputStream(socket.getInputStream())
            // the length and the id of the packet: status response
            input.readVarInt() > 0 && input.readVarInt() == 0
        }
    } catch (_: IOException) {
        false
    }

    // Windows retries a refused connection for seconds, but a local server accepts it at once
    private fun connect(): Socket {
        val socket = Socket()
        try {
            socket.connect(InetSocketAddress(host, port), 300)
        } catch (e: IOException) {
            socket.close()
            throw e
        }
        return socket
    }

    companion object {
        private const val DEFAULT_PORT = 25565
        private val PORT_OPTIONS = setOf("-p", "--port", "--server-port")
        private val HOST_OPTIONS = setOf("-h", "--host", "--server-ip")

        /**
         * A server with one of them listens on every address, but a client can't connect to it.
         */
        private val WILDCARD_HOSTS = setOf("", "0.0.0.0", "::")

        /**
         * The options of the server win over its `server.properties`, which doesn't exist before the first run.
         */
        fun find(serverDir: File, programArgs: List<String>): DebugServerAddress {
            val properties = Properties()
            val file = serverDir.resolve("server.properties")
            if (file.isFile) {
                file.reader().use { properties.load(it) }
            }
            val port = findOption(programArgs, PORT_OPTIONS) ?: properties.getProperty("server-port")
            val host = findOption(programArgs, HOST_OPTIONS) ?: properties.getProperty("server-ip")
            return DebugServerAddress(
                host?.trim()?.removeSurrounding("[", "]")?.takeIf { it !in WILDCARD_HOSTS } ?: "localhost",
                port?.trim()?.toIntOrNull()?.takeIf { it in 1..65535 } ?: DEFAULT_PORT,
            )
        }

        private fun findOption(args: List<String>, names: Set<String>): String? {
            args.forEachIndexed { i, arg ->
                if (arg in names) return args.getOrNull(i + 1)
                if (arg.substringBefore("=") in names) return arg.substringAfter("=")
            }
            return null
        }
    }
}

private fun DataOutputStream.writePacket(body: DataOutputStream.() -> Unit) {
    val bytes = ByteArrayOutputStream()
    DataOutputStream(bytes).body()
    writeVarInt(bytes.size())
    write(bytes.toByteArray())
    flush()
}

private fun DataOutputStream.writeVarInt(value: Int) {
    var rest = value
    while (rest and 0x7F.inv() != 0) {
        writeByte((rest and 0x7F) or 0x80)
        rest = rest ushr 7
    }
    writeByte(rest)
}

private fun DataInputStream.readVarInt(): Int {
    var result = 0
    for (shift in 0 until 35 step 7) {
        val byte = readUnsignedByte()
        result = result or ((byte and 0x7F) shl shift)
        if (byte and 0x80 == 0) return result
    }
    throw IOException("VarInt is too long")
}
