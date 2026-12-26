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
import org.tomlj.TomlTable
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class TomlMcpConfigTest {
    private fun jar(version: String = "4.2.0", project: String = "") = "C:/p/${project}mcp/mcp-server-$version.jar"

    private val options = mapOf("--server" to "C:/p/paper", "--client" to "C:/p/client")
    private val optionArgs = """"--server", "C:/p/paper", "--client", "C:/p/client""""

    private fun server(jar: String = jar(), project: String = "my-plugin") = McpServer(jar, options, project)

    private fun register(config: String, server: McpServer = server()) = TomlMcpConfig.register(config, server).text

    private fun entry(name: String = "minecraft") =
        "[mcp_servers.$name]\ncommand = \"java\"\nargs = [\"-jar\", \"${jar()}\", $optionArgs]\n"

    private fun namesIn(config: String): Set<String> {
        val result = Toml.parse(config)
        assertEquals(emptyList(), result.errors())
        return (result.get(listOf("mcp_servers")) as TomlTable).keySet()
    }

    @Test
    fun `creates the file`() {
        assertEquals(entry(), register(""))
        assertEquals(McpConfig(entry(), "minecraft"), TomlMcpConfig.register(entry(), server()))
    }

    @Test
    fun `adds the server without changing anything else`() {
        val config = """
            # 내 설정
            model = "gpt" # comment
            ratio = 1.10

            [mcp_servers.other] # comment
            command = 'C:\x\other.exe'
            startup_timeout_sec = 20

            [projects.'C:\p']
            trust_level = "trusted"
        """.trimIndent()
        assertEquals("$config\n\n${entry()}", register(config))
        assertEquals("$config\n\n${entry()}", register("$config\n"))
    }

    @Test
    fun `keeps the line ends and the byte order mark`() {
        val config = "\uFEFFmodel = \"gpt\"\r\n"
        val updated = register(config)
        assertEquals("$config\r\n${entry().replace("\n", "\r\n")}", updated)
        assertEquals("minecraft", TomlMcpConfig.findName(updated, server()))
        assertEquals(updated.replace("4.2.0", "4.3.0"), register(updated, server(jar("4.3.0"))))
    }

    @Test
    fun `updates the version and keeps the rest`() {
        val config = """
            [mcp_servers.game] # 😀 comment
            command = "/jdk/bin/java"
            args = [ "-Xmx256m",	"😀", '-jar', # comment
              'C:\p\mcp\mcp-server-4.2.0.jar', "--server", "other", "--client", "" ] # comment
            startup_timeout_sec = 20
            env = { EXTRA = "1" }

            [other]
            x = 1
        """.trimIndent()
        assertEquals(
            config.replace("""'C:\p\mcp\mcp-server-4.2.0.jar'""", "\"${jar("4.3.0-rc-1")}\""),
            register(config, server(jar("4.3.0-rc-1")))
        )
    }

    @Test
    fun `adds the missing options like the arguments before them`() {
        fun config(args: String) = "[mcp_servers.minecraft]\nargs = $args\ncommand = \"java\"\n"
        assertEquals(
            config("""["-jar", "${jar()}", $optionArgs]"""),
            register(config("""["-jar", "${jar("1")}"]"""))
        )
        assertEquals(
            config("[\n    \"-jar\",\n    \"${jar()}\", \"--server\",\n    \"x\",\n    \"--client\",\n    \"C:/p/client\", # comment\n]"),
            register(config("[\n    \"-jar\",\n    \"${jar()}\", \"--server\",\n    \"x\", # comment\n]"))
        )
    }

    @Test
    fun `finds the arguments however they are written`() {
        for (config in listOf(
            """mcp_servers = { minecraft = { command = "java", args = ["-jar", "${jar("1")}"] } }""",
            """mcp_servers."my game".args = ["${jar("1")}"]""",
            "[mcp_servers]\nminecraft.args = [\"\"\"${jar("1")}\"\"\"]",
            "[mcp_servers.minecraft]\nargs = [ '''a\"'\\''', \"q\\\"\\\\\", '${jar("1")}' ]",
        )) {
            val updated = register(config)
            assertEquals(namesIn(config), namesIn(updated), config)
            assertContains(updated, "\"${jar()}\", $optionArgs", message = config)
        }
    }

    @Test
    fun `doesn't replace another server with the same name`() {
        val config = "[mcp_servers.minecraft]\ncommand = \"other\"\n"
        val updated = register(config)
        assertEquals("$config\n${entry("minecraft-my-plugin")}", updated)
        assertNull(TomlMcpConfig.findName(updated, server(jar(project = "another/"))))
        assertEquals(
            setOf("minecraft", "minecraft-my-plugin", "minecraft-another"),
            namesIn(register(updated, server(jar(project = "another/"), "another")))
        )
    }

    @Test
    fun `escapes what isn't allowed in a string`() {
        val path = "C:/\"q\"/한글 \t/mcp/mcp-server-1.jar"
        val updated = register("", server(path))
        assertEquals(path, Toml.parse(updated).getArray("mcp_servers.minecraft.args")!!.getString(1))
        assertEquals("minecraft", TomlMcpConfig.findName(updated, server(path)))
    }

    @Test
    fun `refuses a broken file`() {
        for (config in listOf("[mcp_servers.x", "a = 1\na = 2", "mcp_servers = 1", "[[mcp_servers]]\nx = 1", "{}")) {
            assertFailsWith<IOException>(config) { register(config) }
            assertFailsWith<IOException>(config) { TomlMcpConfig.findName(config, server()) }
        }
    }

    @Test
    fun `tells what to write if it can't be changed`() {
        // nothing can be added to an inline table from outside
        val added = assertFailsWith<McpConfigEditException> { register("""mcp_servers = { x = { command = "y" } }""") }
        assertContains(added.message, entry().trim())
        // there is no place after the last argument that is known to be right
        val updated = assertFailsWith<McpConfigEditException> {
            register("[mcp_servers.x]\nargs = [\"${jar()}\", 1]")
        }
        assertContains(updated.message, "args = [\"${jar()}\", 1, $optionArgs]")
    }
}
