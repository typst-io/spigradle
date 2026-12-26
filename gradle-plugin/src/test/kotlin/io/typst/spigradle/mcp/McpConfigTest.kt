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

import io.typst.spigradle.YamlValue
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class McpConfigTest {
    private fun jar(project: String = "", version: String = "4.2.0") =
        "\${CLAUDE_PROJECT_DIR:-.}/$project.gradle/spigradle-debug/mcp/mcp-server-$version.jar"

    private val options = mapOf("--server" to "a/paper", "--client" to "a/client")
    private val optionArgs = listOf("--server", "a/paper", "--client", "a/client")

    private fun register(config: String, jar: String = jar(), project: String = "my-plugin") =
        JsonMcpConfig.register(config, McpServer(jar, options, project)).text

    private fun serversOf(config: String) = YamlValue.parseJson(config).get("mcpServers").asMap().orEmpty()

    @Test
    fun `creates the file`() {
        assertEquals(
            """
            {
              "mcpServers": {
                "minecraft": {
                  "command": "java",
                  "args": [
                    "-jar",
                    "${jar()}",
                    "--server",
                    "a/paper",
                    "--client",
                    "a/client"
                  ]
                }
              }
            }

            """.trimIndent(),
            register("")
        )
    }

    @Test
    fun `keeps the other servers and settings`() {
        // tabs, unicode and escapes are valid in JSON
        val config = "{\n\t\"note\": \"한글 \\\"q\\\" C:\\\\x <&>\",\n\t\"mcpServers\": {\n\t\t\"other\": " +
                "{\"type\": \"http\", \"url\": \"https://example.com/mcp\", \"timeout\": 1000, \"on\": true, \"x\": null}\n\t}\n}\n"
        val updated = register(config)
        assertContains(updated, "\"note\": \"한글 \\\"q\\\" C:\\\\x <&>\"")
        assertEquals(serversOf(config)["other"], serversOf(updated)["other"])
        assertEquals(setOf("other", "minecraft"), serversOf(updated).keys)
    }

    @Test
    fun `refuses a broken file instead of losing a part of it`() {
        for (config in listOf(
            """{"mcpServers": {}}, "other": {}}""", """{"mcpServers": {}} // comment""", """{"mcpServers": {""", "[1",
            // valid, but nothing can be registered in it
            "[1]", """{"mcpServers": []}""",
        )) {
            assertFailsWith<IOException>(config) { register(config) }
        }
    }

    @Test
    fun `keeps numbers and accepts a byte order mark`() {
        val updated = register("\uFEFF{\"a\": 12345678901234567890, \"b\": 1.10}")
        assertContains(updated, "\"a\": 12345678901234567890")
        assertContains(updated, "\"b\": 1.10")
    }

    @Test
    fun `is unchanged when it's already registered`() {
        // even if it's formatted or named differently
        val config = register("").replace(Regex("\\s+"), " ").replace("\"minecraft\"", "\"game\"")
        val server = McpServer(jar(), options, "my-plugin")
        assertEquals(McpConfig(config, "game"), JsonMcpConfig.register(config, server))
        assertEquals("game", JsonMcpConfig.findName(config, server))
        assertNull(JsonMcpConfig.findName(config, McpServer(jar("another/"), options, "another")))
    }

    @Test
    fun `updates the version and keeps the added settings`() {
        val config = """
            {"mcpServers": {"minecraft": {
              "command": "/jdk/bin/java", "args": ["-Xmx256m", "-jar", "${jar(version = "4.2.0")}"], "env": {"EXTRA": "1"}
            }}}
        """.trimIndent()
        assertEquals(
            mapOf(
                "command" to "/jdk/bin/java",
                "args" to listOf("-Xmx256m", "-jar", jar(version = "4.3.0-rc-1")) + optionArgs,
                "env" to mapOf("EXTRA" to "1"),
            ),
            serversOf(register(config, jar(version = "4.3.0-rc-1"))).values.single().value
        )
    }

    @Test
    fun `keeps the changed options`() {
        val config = """{"mcpServers": {"minecraft": {"args": ["-jar", "${jar()}", "--server", "other"]}}}"""
        assertEquals(
            listOf("-jar", jar(), "--server", "other", "--client", "a/client"),
            serversOf(register(config)).getValue("minecraft").get("args").value
        )
    }

    @Test
    fun `finds a path written with backslashes`() {
        val config = """{"mcpServers": {"minecraft": {"args": ["-jar", "C:\\x\\mcp\\mcp-server-4.2.0.jar"]}}}"""
        val updated = register(config, "C:/x/mcp/mcp-server-4.3.0.jar")
        assertEquals(setOf("minecraft"), serversOf(updated).keys)
        assertContains(updated, "C:/x/mcp/mcp-server-4.3.0.jar")
    }

    @Test
    fun `doesn't replace another server with the same name`() {
        val config = """{"mcpServers": {"minecraft": {"command": "other"}}}"""
        val updated = register(config)
        assertEquals(setOf("minecraft", "minecraft-my-plugin"), serversOf(updated).keys)
        assertEquals("other", serversOf(updated).getValue("minecraft").get("command").value)
        // another project of the same build
        assertEquals(
            setOf("minecraft", "minecraft-my-plugin", "minecraft-another"),
            serversOf(register(updated, jar("another/"), "another")).keys
        )
    }

    @Test
    fun `server name has only the characters that every tool accepts`() {
        val config = register(register(""), jar("another/"), "내 plugin.v2")
        assertEquals(setOf("minecraft", "minecraft---plugin-v2"), serversOf(config).keys)
    }
}
