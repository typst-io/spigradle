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

package io.typst.spigradle.mcp

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.google.gson.stream.MalformedJsonException
import java.io.IOException
import java.io.StringReader

/**
 * The JSON configuration of MCP servers that AI tools read, e.g. `.mcp.json` of Claude Code.
 *
 * @property serverName the name that the MCP server is registered with
 */
internal data class McpConfig(val text: String, val serverName: String) {
    companion object {
        private const val SERVER_NAME = "minecraft"

        private val GSON = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().serializeNulls().create()

        /**
         * Registers the MCP server [jar] in the JSON [config], or updates it if it's already registered: its version
         * is replaced and the missing [options] are added, but the options and settings that it has are kept.
         * The rest of [config] is kept too, and it's returned as it is if there's nothing to change.
         *
         * The server is named `minecraft`, or `minecraft-<projectName>` if that's taken, e.g. by another project of
         * the same build.
         *
         * @param jar the path to `mcp-server-<version>.jar`, separated by `/`
         * @param options the options of the MCP server with their values
         * @throws IOException if [config] isn't valid JSON, or has something else where an object is expected
         */
        fun register(config: String, jar: String, options: Map<String, String>, projectName: String): McpConfig {
            val root = if (config.isBlank()) JsonObject() else asJsonObject(parse(config))
            val servers = asJsonObject(root["mcpServers"])
            val registeredName = servers.keySet().firstOrNull { name ->
                argsOf(servers[name]).any { isSameServer(it, jar) }
            }
            val name = registeredName ?: findFreeName(servers.keySet(), projectName)
            val oldArgs = argsOf(servers[name])
            val args = if (registeredName != null) {
                oldArgs.map { if (isSameServer(it, jar)) JsonPrimitive(jar) else it }
            } else {
                listOf(JsonPrimitive("-jar"), JsonPrimitive(jar))
            }
            val newArgs = args + options.filterKeys { JsonPrimitive(it) !in args }
                .flatMap { (option, value) -> listOf(JsonPrimitive(option), JsonPrimitive(value)) }
            if (newArgs == oldArgs) return McpConfig(config, name)

            val server = if (registeredName != null) asJsonObject(servers[name]) else {
                JsonObject().apply { addProperty("command", "java") }
            }
            server.add("args", JsonArray().apply { newArgs.forEach { add(it) } })
            servers.add(name, server)
            root.add("mcpServers", servers)
            return McpConfig(GSON.toJson(root) + "\n", name)
        }

        // people edit the file, so it has mistakes, which other parsers ignore: what they ignore would get lost
        private fun parse(config: String): JsonElement {
            val reader = JsonReader(StringReader(config))
            // unlike JsonParser, it doesn't accept more than JSON
            val root = GSON.getAdapter(JsonElement::class.java).read(reader)
            if (reader.peek() != JsonToken.END_DOCUMENT) {
                throw MalformedJsonException("there is something after the end of the object")
            }
            return root
        }

        private fun argsOf(server: JsonElement?): List<JsonElement> =
            ((server as? JsonObject)?.get("args") as? JsonArray)?.toList().orEmpty()

        /**
         * Whether [arg] is the path to any version of [jar]. Each project has its own directory.
         */
        private fun isSameServer(arg: JsonElement, jar: String): Boolean {
            fun withoutVersion(path: String) = path.replace('\\', '/').substringBeforeLast("/mcp-server-", "")
            return arg is JsonPrimitive && arg.isString && withoutVersion(arg.asString) == withoutVersion(jar)
        }

        private fun findFreeName(names: Set<String>, projectName: String): String =
            (sequenceOf(SERVER_NAME, "$SERVER_NAME-$projectName") +
                    generateSequence(2) { it + 1 }.map { "$SERVER_NAME-$projectName-$it" })
                .first { it !in names }

        private fun asJsonObject(value: JsonElement?): JsonObject = when {
            value == null || value.isJsonNull -> JsonObject()
            value is JsonObject -> value
            else -> throw MalformedJsonException("expected an object, but was $value")
        }
    }
}
