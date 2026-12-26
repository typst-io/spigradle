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

import org.tomlj.Toml
import org.tomlj.TomlArray
import org.tomlj.TomlPosition
import org.tomlj.TomlTable
import java.io.IOException

/**
 * Lists the servers in the table `mcp_servers`, which Codex does.
 *
 * It changes only the text that it has to, so that the comments and the formatting of the user are kept.
 */
internal object TomlMcpConfig : McpConfigFormat {
    private const val SERVERS = "mcp_servers"
    private const val BYTE_ORDER_MARK = "\uFEFF"
    private val BARE_KEY = Regex("[A-Za-z0-9_-]+")

    override val displayName: String = "TOML"

    override fun findName(config: String, server: McpServer): String? = findName(serversOf(parse(config)), server)

    override fun register(config: String, server: McpServer): McpConfig {
        // the parser refuses it
        val prefix = if (config.startsWith(BYTE_ORDER_MARK)) BYTE_ORDER_MARK else ""
        val body = config.removePrefix(prefix)
        val root = parse(body)
        val servers = serversOf(root)
        val name = findName(servers, server)
        val result = if (name == null) {
            add(body, root, server.findFreeName(servers?.keySet().orEmpty()), server)
        } else {
            update(body, root, name, server)
        }
        return result.copy(text = prefix + result.text)
    }

    private fun add(config: String, root: TomlTable, name: String, server: McpServer): McpConfig {
        val args = server.createArgs()
        val lineEnd = if ("\r\n" in config) "\r\n" else "\n"
        val entry = listOf(
            "[$SERVERS.${if (BARE_KEY.matches(name)) name else format(name)}]",
            "command = \"java\"",
            "args = [${args.joinToString { format(it) }}]",
        )
        val separator = when {
            config.isBlank() -> ""
            config.endsWith("\n") -> lineEnd
            else -> lineEnd + lineEnd
        }
        val text = config + separator + entry.joinToString("") { it + lineEnd }
        requireOnlyChange(root, text, name, entry) { mapOf("command" to "java", "args" to args) }
        return McpConfig(text, name)
    }

    private fun update(config: String, root: TomlTable, name: String, server: McpServer): McpConfig {
        val array = argsOf(serversOf(root)?.get(listOf(name)))!!
        val oldArgs = toPlain(array) as List<*>
        val missingArgs = server.createMissingArgs(oldArgs.filterIsInstance<String>())
        val newArgs = oldArgs.map { if (it is String && server.isSame(it)) server.jar else it } + missingArgs
        if (newArgs == oldArgs) return McpConfig(config, name)

        val text = StringBuilder(config)
        // from the end, so that the positions before it stay valid
        for (index in oldArgs.indices.reversed()) {
            val start = offsetOf(config, array.inputPositionOf(index)!!)
            val isLast = index == oldArgs.lastIndex
            if (newArgs[index] == oldArgs[index] && !(isLast && missingArgs.isNotEmpty())) continue
            val end = findEndOfString(config, start) ?: continue
            if (isLast) {
                // each argument has its own line if the last one does
                val indent = config.substring(config.lastIndexOf('\n', start) + 1, start)
                val separator = if (indent.isBlank()) (if ("\r\n" in config) ",\r\n" else ",\n") + indent else ", "
                text.insert(end, missingArgs.joinToString("") { separator + format(it) })
            }
            if (newArgs[index] != oldArgs[index]) {
                text.replace(start, end, format(server.jar))
            }
        }
        val entry = listOf("args = [${newArgs.joinToString { if (it is String) format(it) else "$it" }}]")
        requireOnlyChange(root, text.toString(), name, entry) { it + ("args" to newArgs) }
        return McpConfig(text.toString(), name)
    }

    /**
     * Fails unless [text] is the same as [before] except for [change] of the server [name].
     *
     * @param entry what the user has to write otherwise
     */
    private fun requireOnlyChange(
        before: TomlTable, text: String, name: String, entry: List<String>, change: (Map<*, *>) -> Map<*, *>,
    ) {
        val root = toPlain(before) as Map<*, *>
        val servers = root[SERVERS] as Map<*, *>? ?: emptyMap<Any, Any>()
        val server = servers[name] as Map<*, *>? ?: emptyMap<Any, Any>()
        val expected = root + (SERVERS to servers + (name to change(server)))
        val problem = try {
            if (toPlain(parse(text)) == expected) return else "its content would change"
        } catch (e: IOException) {
            e.message
        }
        throw McpConfigEditException(
            "$problem. Write it into the server '$name' by yourself:\n\n${entry.joinToString("\n")}\n"
        )
    }

    private fun parse(config: String): TomlTable {
        val result = Toml.parse(config.removePrefix(BYTE_ORDER_MARK))
        if (result.hasErrors()) throw IOException(result.errors().joinToString())
        return result
    }

    private fun serversOf(root: TomlTable): TomlTable? = when (val servers = root.get(listOf(SERVERS))) {
        null -> null
        is TomlTable -> servers
        else -> throw IOException("expected the table '$SERVERS', but was ${toPlain(servers)}")
    }

    private fun findName(servers: TomlTable?, server: McpServer): String? = servers?.keySet()?.firstOrNull { name ->
        val args = argsOf(servers.get(listOf(name))) ?: return@firstOrNull false
        (toPlain(args) as List<*>).any { it is String && server.isSame(it) }
    }

    private fun argsOf(server: Any?): TomlArray? = (server as? TomlTable)?.get(listOf("args")) as? TomlArray

    /**
     * Unlike the types of the parser, the result can be compared.
     */
    private fun toPlain(value: Any?): Any? = when (value) {
        is TomlTable -> value.keySet().associateWith { toPlain(value.get(listOf(it))) }
        is TomlArray -> (0 until value.size()).map { toPlain(value.get(it)) }
        else -> value
    }

    private fun offsetOf(text: String, position: TomlPosition): Int {
        var lineStart = 0
        repeat(position.line() - 1) { lineStart = text.indexOf('\n', lineStart) + 1 }
        return text.offsetByCodePoints(lineStart, position.column() - 1)
    }

    /**
     * @return the offset after the string at [start], or null if there is something else
     */
    private fun findEndOfString(text: String, start: Int): Int? {
        val quote = text[start]
        if (quote != '"' && quote != '\'') return null
        val delimiter = quote.toString().repeat(3).takeIf { text.startsWith(it, start) } ?: quote.toString()
        var end = start + delimiter.length
        while (!text.startsWith(delimiter, end)) {
            end += if (quote == '"' && text[end] == '\\') 2 else 1
        }
        end += delimiter.length
        // the content of a multi-line string can end with quotes too
        while (delimiter.length == 3 && text.getOrNull(end) == quote) end++
        return end
    }

    private fun format(value: String): String = buildString {
        append('"')
        for (char in value) {
            when {
                char == '"' || char == '\\' -> append('\\').append(char)
                char < ' ' || char == '\u007F' -> append("\\u%04X".format(char.code))
                else -> append(char)
            }
        }
        append('"')
    }
}
