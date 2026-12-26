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
import io.typst.spigradle.client.strings
import io.typst.spigradle.createDirectories
import io.typst.spigradle.writeGroovy
import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.io.TempDir
import org.tomlj.Toml
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class McpSetupGradleTest {
    @TempDir
    lateinit var dir: File

    private val serverJar = ".gradle/spigradle-debug/mcp/mcp-server-${McpJar.VERSION}.jar"
    private val pluginJar = ".gradle/spigradle-debug/paper/plugins/paper-mcp.jar"
    private val instructions = ".gradle/spigradle-debug/mcp/instructions.md"

    private fun expectedArgs(root: String): List<String> = listOf(
        "-jar", "$root/$serverJar",
        "--server", "$root/.gradle/spigradle-debug/paper",
        "--client", "$root/.gradle/spigradle-debug/client",
        "--instructions", "$root/$instructions",
    )

    @BeforeTest
    fun setup() {
        dir.resolve("settings.gradle").writeGroovy("rootProject.name = 'main'\ninclude('sub')")
        for (path in listOf("build.gradle", "sub/build.gradle")) {
            dir.resolve(path).createDirectories().writeGroovy(
                """
                plugins {
                    id 'java'
                    id 'io.typst.spigradle.spigot'
                }
                spigot {
                    main = 'demo.Main'
                }
                debugSpigot {
                    version.set('1.21.8')
                    eula.set(true)
                }
                // not the one of who runs the tests
                setupMcp {
                    homeDir = rootProject.file('home')
                }
                """.trimIndent()
            )
        }
    }

    private fun runner(vararg args: String): GradleRunner = GradleRunner.create()
        .withProjectDir(dir)
        .withPluginClasspath()
        .withArguments(*args, "--configuration-cache", "--stacktrace")

    private fun build(vararg args: String): BuildResult = runner(*args).build().also { println(it.output) }

    private fun registeredArgs(file: String = ".mcp.json"): Map<String, List<String>> {
        val config = dir.resolve(file)
        if (config.extension == "toml") {
            val servers = Toml.parse(config.toPath()).getTable("mcp_servers")!!
            return servers.keySet().associateWith { name ->
                servers.getTable(listOf(name))!!.getArray("args")!!.toList().map { it as String }
            }
        }
        return YamlValue.parseJson(config.readText()).get("mcpServers").asMap().orEmpty()
            .mapValues { it.value.strings("args") }
    }

    private val absoluteRoot: String get() = dir.canonicalFile.invariantSeparatorsPath

    /**
     * What `setupMcp` writes, except for the config files.
     */
    private fun writtenFiles(): List<String> = listOf(serverJar, pluginJar, instructions).filter { dir.resolve(it).exists() }

    @Test
    fun `sets up a project once`() {
        val oldJar = dir.resolve(".gradle/spigradle-debug/mcp/mcp-server-0.0.1.jar").createDirectories()
        oldJar.writeText("old")

        val first = build(":setupMcp")
        assertContains(first.output, "Configuration cache entry stored.")
        assertEquals(listOf(":setupMcp"), first.tasks.map { it.path })
        assertContains(first.output, "Restart the AI tool")
        assertContains(first.output, "./gradlew debugMain")
        assertTrue(dir.resolve(serverJar).isFile)
        assertTrue(dir.resolve(pluginJar).isFile)
        assertFalse(oldJar.exists())
        assertContains(dir.resolve(instructions).readText(), "`./gradlew debugMain`")
        assertContains(dir.resolve(instructions).readText(), "`./gradlew runClient --hidden`")
        assertEquals(mapOf("minecraft" to expectedArgs("\${CLAUDE_PROJECT_DIR:-.}")), registeredArgs())

        val files = listOf(".mcp.json", serverJar, pluginJar, instructions).map { dir.resolve(it) }
        files.forEach { it.setLastModified(1_000_000) }
        val second = build(":setupMcp")
        assertContains(second.output, "Reusing configuration cache.")
        assertContains(second.output, "already registered")
        assertFalse("Restart the AI tool" in second.output)
        assertEquals(listOf(1_000_000L), files.map { it.lastModified() }.distinct())
    }

    @Test
    fun `projects of a build share the config file`() {
        val result = build("setupMcp", "--parallel")
        assertContains(result.output, "./gradlew sub:debugSub")
        assertEquals(
            setOf(expectedArgs("\${CLAUDE_PROJECT_DIR:-.}"), expectedArgs("\${CLAUDE_PROJECT_DIR:-.}/sub")),
            registeredArgs().values.toSet()
        )
        assertContains(dir.resolve("sub/$instructions").readText(), "`./gradlew sub:runClient --hidden`")
        assertTrue(dir.resolve("sub/$pluginJar").isFile)
    }

    @Test
    fun `other config file has absolute paths`() {
        dir.resolve("build.gradle").writeGroovy(
            """
            plugins {
                id 'io.typst.spigradle.spigot'
            }
            tasks.named('setupMcp') {
                configFiles.from('.cursor/mcp.json')
            }
            """.trimIndent()
        )
        build(":setupMcp")
        assertEquals(
            mapOf("minecraft" to expectedArgs(absoluteRoot)),
            registeredArgs(".cursor/mcp.json")
        )
        assertFalse(dir.resolve(".mcp.json").exists())

        // it's registered there, so it isn't left with the old version
        dir.resolve(".cursor/mcp.json").apply { writeText(readText().replace(McpJar.VERSION, "0.0.1")) }
        build(":setupMcp", "--agent=codex")
        assertEquals(mapOf("minecraft" to expectedArgs(absoluteRoot)), registeredArgs(".cursor/mcp.json"))
        assertEquals(mapOf("minecraft" to expectedArgs(absoluteRoot)), registeredArgs(".codex/config.toml"))
    }

    @Test
    fun `chosen tools are set up with the registered ones`() {
        build(":setupMcp")
        // as if Spigradle were updated
        dir.resolve(".mcp.json").apply { writeText(readText().replace(McpJar.VERSION, "0.0.1")) }
        val oldJar = dir.resolve(".gradle/spigradle-debug/mcp/mcp-server-0.0.1.jar").apply { writeText("old") }

        val result = build(":setupMcp", "--agent=codex", "--agent=codex")
        assertContains(result.output, "Trust the project in Codex")
        assertContains(result.output, "Don't commit ${File(".codex/config.toml").path}")
        assertFalse(oldJar.exists())
        assertEquals(mapOf("minecraft" to expectedArgs("\${CLAUDE_PROJECT_DIR:-.}")), registeredArgs())
        assertEquals(mapOf("minecraft" to expectedArgs(absoluteRoot)), registeredArgs(".codex/config.toml"))
        // Gradle would create it if the file were an output
        assertFalse(dir.resolve(".agents").exists())

        // both are registered now, so there is nothing to choose
        assertEquals(2, Regex("already registered").findAll(build(":setupMcp").output).count())
    }

    @Test
    fun `nothing is changed if there are several tools to choose from`() {
        dir.resolve("home/.claude").mkdirs()
        dir.resolve("home/.codex").mkdirs()
        for (task in listOf(":setupMcp", "setupMcp")) {
            val result = runner(task, "--continue").buildAndFail()
            assertContains(result.output, "claude, codex.")
            assertContains(result.output, "./gradlew setupMcp --agent=claude --agent=codex")
            assertEquals(emptyList(), writtenFiles())
            assertEquals(emptyList(), listOf(".mcp.json", ".codex", ".agents").filter { dir.resolve(it).exists() })
        }

        // it's found when the task runs, so the project doesn't have to be configured again
        dir.resolve("home/.claude").delete()
        val result = build(":setupMcp", "--continue")
        assertContains(result.output, "Reusing configuration cache.")
        assertContains(result.output, "Only codex is found")
        assertEquals(setOf("minecraft"), registeredArgs(".codex/config.toml").keys)
        assertFalse(dir.resolve(".mcp.json").exists())
    }

    @Test
    fun `unknown tool is refused with the known ones`() {
        val result = runner(":setupMcp", "--agent=cursor").buildAndFail()
        assertContains(result.output, "CLAUDE, CODEX, ANTIGRAVITY")
        assertEquals(emptyList(), writtenFiles())
    }

    @Test
    fun `works with an old version of Gradle`() {
        runner("setupMcp", "--agent=claude", "--agent=codex", "--agent=antigravity", "--parallel")
            .withGradleVersion("8.14.3").build()
        for (file in listOf(".mcp.json", ".codex/config.toml", ".agents/mcp_config.json")) {
            assertEquals(2, registeredArgs(file).size, file)
        }
    }

    @Test
    fun `MCP server accepts the registered arguments`() {
        build(":setupMcp", "--agent=claude", "--agent=codex", "--agent=antigravity")
        val java = File(System.getProperty("java.home"), "bin/java").path
        // Codex and Antigravity can be started in a subdirectory
        for ((file, workingDir) in mapOf(
            ".mcp.json" to dir, ".codex/config.toml" to dir.resolve("sub"), ".agents/mcp_config.json" to dir.resolve("sub")
        )) {
            val args = registeredArgs(file).values.single().map { it.replace("\${CLAUDE_PROJECT_DIR:-.}", ".") }
            val output = dir.resolve("output.txt")
            val process = ProcessBuilder(listOf(java) + args).directory(workingDir)
                .redirectErrorStream(true).redirectOutput(output).start()
            try {
                // it stops when the input ends, and fails at once if it can't read the arguments or the instructions
                process.outputStream.close()
                assertTrue(process.waitFor(30, TimeUnit.SECONDS))
            } finally {
                process.destroyForcibly()
            }
            assertEquals(0, process.exitValue(), "$file: ${output.readText()}")
        }
    }

    @Test
    fun `config file in another encoding is left as it is`() {
        val config = "{\"note\": \"한글\"}".toByteArray(charset("MS949"))
        dir.resolve(".mcp.json").writeBytes(config)
        val result = runner(":setupMcp").buildAndFail()
        assertContains(result.output, "isn't valid JSON in UTF-8, fix it first")
        assertContentEquals(config, dir.resolve(".mcp.json").readBytes())
        assertEquals(emptyList(), writtenFiles())
    }

    @Test
    fun `nothing is changed if one of the files is broken`() {
        val broken = dir.resolve(".codex/config.toml").createDirectories().apply { writeText("[mcp_servers") }
        // it may be registered there, even if another tool is chosen
        val result = runner(":setupMcp", "--agent=claude").buildAndFail()
        assertContains(result.output, "isn't valid TOML in UTF-8, fix it first")
        assertEquals("[mcp_servers", broken.readText())
        assertFalse(dir.resolve(".mcp.json").exists())
        assertEquals(emptyList(), writtenFiles())
    }

    @Test
    fun `debug server starts after the setup only if both are requested`() {
        val both = build(":debugMain", ":setupMcp", "--dry-run").tasksInOrder()
        for (name in listOf(":copyArtifactJar", ":preparePluginDependencies", ":debugMain")) {
            assertContains(both, name)
            assertTrue(both.indexOf(":setupMcp") < both.indexOf(name), name)
        }
        assertFalse(":setupMcp" in build(":debugMain", ":runClient", "--dry-run").tasksInOrder())
    }

    private fun BuildResult.tasksInOrder(): List<String> =
        output.lines().filter { it.endsWith(" SKIPPED") }.map { it.removeSuffix(" SKIPPED") }
}
