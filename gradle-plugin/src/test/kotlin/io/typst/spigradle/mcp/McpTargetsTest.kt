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

import io.typst.spigradle.createDirectories
import org.gradle.api.GradleException
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

class McpTargetsTest {
    @TempDir
    lateinit var root: File

    @TempDir
    lateinit var home: File

    private val claude get() = root.resolve(".mcp.json")
    private val codex get() = root.resolve(".codex/config.toml")
    private val antigravity get() = root.resolve(".agents/mcp_config.json")

    private fun find(chosen: Set<File> = emptySet(), registered: Set<File> = emptySet()) =
        McpTargets.find(chosen, registered, root, home)

    private fun File.create() = createDirectories().writeText("")

    @Test
    fun `chosen files come with the registered ones`() {
        listOf(claude, codex, antigravity).forEach { it.create() }
        assertEquals(McpTargets(setOf(codex)), find(chosen = setOf(codex)))
        assertEquals(McpTargets(setOf(codex, claude)), find(chosen = setOf(codex), registered = setOf(claude)))
    }

    @Test
    fun `registered files are updated even if there are several`() {
        listOf(claude, codex, antigravity).forEach { it.create() }
        assertEquals(McpTargets(setOf(claude, codex)), find(registered = setOf(claude, codex)))
    }

    @Test
    fun `the only file in the project is used whatever is in the home directory`() {
        listOf(".claude", ".codex", ".gemini/config").forEach { home.resolve(it).mkdirs() }
        antigravity.create()
        assertEquals(McpTargets(setOf(antigravity)), find())
    }

    @Test
    fun `several files in the project have to be chosen from`() {
        home.resolve(".codex").mkdirs()
        claude.create()
        codex.create()
        val message = assertFailsWith<GradleException> { find() }.message!!
        assertContains(message, "in this project: claude, codex.")
        assertContains(message, "./gradlew setupMcp --agent=claude --agent=codex")
    }

    @Test
    fun `the only tool in the home directory is used`() {
        // other programs use the directories too
        root.resolve(".agents/skills").mkdirs()
        root.resolve(".codex").mkdirs()
        for ((path, file) in mapOf(
            ".claude" to claude, ".claude.json" to claude, ".codex" to codex, ".gemini/config" to antigravity
        )) {
            val trace = home.resolve(path).apply { mkdirs() }
            val targets = find()
            assertEquals(setOf(file), targets.files, path)
            assertNotNull(targets.reason, path)
            trace.delete()
        }
    }

    @Test
    fun `several tools in the home directory have to be chosen from`() {
        home.resolve(".codex").mkdirs()
        home.resolve(".gemini/config").mkdirs()
        val message = assertFailsWith<GradleException> { find() }.message!!
        assertContains(message, "$home: codex, antigravity.")
        assertContains(message, "./gradlew setupMcp --agent=codex\n")
        assertFalse("claude" in message)
    }

    @Test
    fun `uses the file of Claude Code if nothing is found`() {
        // of Gemini CLI, which isn't Antigravity
        home.resolve(".gemini").mkdirs()
        assertEquals(McpTargets(setOf(claude)), find())
    }
}
