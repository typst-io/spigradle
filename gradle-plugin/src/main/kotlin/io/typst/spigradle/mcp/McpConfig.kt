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
import java.io.File
import java.io.IOException
import java.io.StringReader

/**
 * The configuration of MCP servers that AI tools read, e.g. `.mcp.json` of Claude Code.
 *
 * @property serverName the name that the MCP server is registered with
 */
internal data class McpConfig(val text: String, val serverName: String)

/**
 * The MCP server to register.
 *
 * @property jar the path to `mcp-server-<version>.jar`, separated by `/`
 * @property options the options of the MCP server with their values
 */
internal class McpServer(
    val jar: String,
    private val options: Map<String, String>,
    private val projectName: String,
) {
    /**
     * The arguments of `java` for a new registration.
     */
    fun createArgs(): List<String> = listOf("-jar", jar).let { it + createMissingArgs(it) }

    /**
     * The options that [args] don't have, with their values.
     */
    fun createMissingArgs(args: Collection<String>): List<String> =
        options.filterKeys { it !in args }.flatMap { (option, value) -> listOf(option, value) }

    /**
     * Whether [arg] is the path to any version of [jar]. Each project has its own directory.
     */
    fun isSame(arg: String): Boolean {
        fun withoutVersion(path: String) = path.replace('\\', '/').substringBeforeLast("/mcp-server-", "")
        return withoutVersion(arg) == withoutVersion(jar)
    }

    /**
     * `minecraft`, or `minecraft-<projectName>` if that's taken, e.g. by another project of the same build.
     */
    fun findFreeName(names: Set<String>): String {
        // Codex refuses the other characters
        val fallback = "$NAME-${projectName.replace(Regex("[^A-Za-z0-9_-]"), "-")}"
        return (sequenceOf(NAME, fallback) + generateSequence(2) { it + 1 }.map { "$fallback-$it" }).first { it !in names }
    }

    private companion object {
        const val NAME = "minecraft"
    }
}

/**
 * How a [McpConfig] is written.
 */
internal interface McpConfigFormat {
    val displayName: String

    /**
     * Finds the name that [server] is registered with in [config], in any version.
     *
     * @throws IOException if [config] isn't valid, or has something else where the servers are expected
     */
    fun findName(config: String, server: McpServer): String?

    /**
     * Registers [server] in [config], or updates it if it's already registered: its version is replaced and the missing
     * options are added, but the options and settings that it has are kept.
     * The rest of [config] is kept too, and it's returned as it is if there's nothing to change.
     *
     * @throws IOException if [config] isn't valid, or has something else where the servers are expected
     * @throws McpConfigEditException if [config] is valid, but can't be changed without the risk of losing something
     */
    fun register(config: String, server: McpServer): McpConfig

    companion object {
        fun of(file: File): McpConfigFormat =
            if (file.extension.equals("toml", ignoreCase = true)) TomlMcpConfig else JsonMcpConfig
    }
}

/**
 * The user has to change the file, [message] tells how.
 */
internal class McpConfigEditException(override val message: String) : Exception(message)

/**
 * Lists the servers in the property `mcpServers`, like most of the AI tools.
 */
internal object JsonMcpConfig : McpConfigFormat {
    private val GSON = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().serializeNulls().create()

    override val displayName: String = "JSON"

    override fun findName(config: String, server: McpServer): String? = findName(serversOf(parse(config)), server)

    override fun register(config: String, server: McpServer): McpConfig {
        val root = parse(config)
        val servers = serversOf(root)
        val registeredName = findName(servers, server)
        val name = registeredName ?: server.findFreeName(servers.keySet())
        val oldArgs = argsOf(servers[name])
        val newArgs = if (registeredName != null) {
            oldArgs.map { if (isSame(it, server)) JsonPrimitive(server.jar) else it } +
                    server.createMissingArgs(oldArgs.mapNotNull { stringOf(it) }).map { JsonPrimitive(it) }
        } else {
            server.createArgs().map { JsonPrimitive(it) }
        }
        if (newArgs == oldArgs) return McpConfig(config, name)

        val entry = if (registeredName != null) asJsonObject(servers[name]) else {
            JsonObject().apply { addProperty("command", "java") }
        }
        entry.add("args", JsonArray().apply { newArgs.forEach { add(it) } })
        servers.add(name, entry)
        root.add("mcpServers", servers)
        return McpConfig(GSON.toJson(root) + "\n", name)
    }

    // people edit the file, so it has mistakes, which other parsers ignore: what they ignore would get lost
    private fun parse(config: String): JsonObject {
        if (config.isBlank()) return JsonObject()
        val reader = JsonReader(StringReader(config))
        // unlike JsonParser, it doesn't accept more than JSON
        val root = GSON.getAdapter(JsonElement::class.java).read(reader)
        if (reader.peek() != JsonToken.END_DOCUMENT) {
            throw MalformedJsonException("there is something after the end of the object")
        }
        return asJsonObject(root)
    }

    private fun serversOf(root: JsonObject): JsonObject = asJsonObject(root["mcpServers"])

    private fun findName(servers: JsonObject, server: McpServer): String? =
        servers.keySet().firstOrNull { name -> argsOf(servers[name]).any { isSame(it, server) } }

    private fun argsOf(server: JsonElement?): List<JsonElement> =
        ((server as? JsonObject)?.get("args") as? JsonArray)?.toList().orEmpty()

    private fun isSame(arg: JsonElement, server: McpServer): Boolean = stringOf(arg)?.let { server.isSame(it) } ?: false

    private fun stringOf(value: JsonElement): String? = (value as? JsonPrimitive)?.takeIf { it.isString }?.asString

    private fun asJsonObject(value: JsonElement?): JsonObject = when {
        value == null || value.isJsonNull -> JsonObject()
        value is JsonObject -> value
        else -> throw MalformedJsonException("expected an object, but was $value")
    }
}
