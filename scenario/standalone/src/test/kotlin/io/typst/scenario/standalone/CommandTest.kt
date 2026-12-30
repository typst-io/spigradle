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

package io.typst.scenario.standalone

import io.typst.spigradle.core.YamlValue
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.io.PrintStream
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class CommandTest {
    @TempDir
    lateinit var dir: File

    private val answer by lazy { dir.resolve("home/eula.txt") }

    /**
     * @param input what is typed or piped, or null if the input stays open without any
     */
    private fun run(vararg args: String, input: String? = ""): Pair<Int, String> {
        val out = ByteArrayOutputStream()
        val stream = input?.byteInputStream() ?: PipedInputStream(PipedOutputStream())
        val eula = Eula(
            answer, stream, isTerminal = false,
            // an answer comes at once, but not on a busy computer
            if (input == null) Duration.ofMillis(200) else Duration.ofSeconds(10),
        )
        val exitCode = Command(dir, dir.resolve("cache"), eula, PrintStream(out, true)).run(args.toList())
        return exitCode to out.toString()
    }

    @Test
    fun `nothing is downloaded or started before the user agrees to the EULA`() {
        dir.resolve("Shop.java").writeText("void main() {}")
        // the input of an AI tool is empty, or open without ever having any
        for (input in listOf("", null)) {
            val (exitCode, output) = run("Shop.java", input = input)
            assertEquals(3, exitCode)
            assertContains(output, "ERROR  Nobody has agreed to the EULA of Minecraft yet: https://aka.ms/MinecraftEULA")
            assertContains(output, "ask the user now whether they agree")
            assertContains(output, "Only after they have said yes, run: echo y | java -jar scenario.jar Shop.java")
        }
        for (input in listOf("n\n", "\n")) {
            assertContains(run("Shop.java", input = input).second, "can't start unless you agree")
        }
        assertContains(run("--window", "Shop.java").second, "run: echo y | java -jar scenario.jar --window Shop.java")
        assertEquals(listOf("Shop.java"), dir.list()?.toList())
    }

    @Test
    fun `answer is remembered`() {
        assertContains(run(input = "y\r\n").second, "Usage:")
        assertContains(answer.readText(), "eula=true")
        assertEquals(3, run(input = null).first) // it only shows the usage

        for (input in listOf("Y", "yes\n", "\uFEFFy\n")) {
            answer.delete()
            assertEquals(0, run(input = input).first)
        }
    }

    @Test
    fun `code from the standard input isn't taken for the answer`() {
        val (exitCode, output) = run("-", input = "y")
        assertEquals(3, exitCode)
        assertContains(output, "run: echo y | java -jar scenario.jar\n".trimEnd())
        assertFalse(answer.exists())
    }

    @Test
    fun `guide is about this command`() {
        val (exitCode, guide) = run("guide")
        assertEquals(0, exitCode)
        assertContains(guide, "java -jar scenario.jar - <<'EOF'")
        assertContains(guide, "var alice = client(\"Player\");")
        assertContains(guide, "Client client(String playerName)")
        assertFalse(Regex("<<[a-z-]+>>|gradle|\"alice\"").containsMatchIn(guide), guide)
    }

    @Test
    fun `mistakes in the command are told before the games start`() {
        assertContains(run("Shop.java").second, "ERROR  There is no file or folder")
        assertContains(run("--help").second, "Usage: java -jar scenario.jar")
        assertEquals(3, run("a", "b").first)
        assertEquals(3, run("--window").first)
        assertEquals(0 to "No game is running", run("stop").let { it.first to it.second.trim() })
        assertFalse(dir.resolve(".scenario").exists())
    }

    @Test
    fun `games of a running scenario aren't stopped`() {
        val lock = dir.resolve(".scenario/lock").apply { parentFile.mkdirs() }.toPath()
        FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
            channel.lock()
            val (exitCode, output) = run("stop")
            assertEquals(3, exitCode)
            assertContains(output, "Another scenario already plays in this folder")
        }
    }

    private fun join(vararg statuses: Map<String, Any?>): List<String> {
        val calls = mutableListOf<String>()
        val left = ArrayDeque(statuses.toList())
        Games.join("127.0.0.1:1234", { method, params ->
            calls += if (method == "status") method else "$method ${params["address"]}"
            // the last one stays
            if (method == "status") YamlValue(if (left.size > 1) left.removeFirst() else left.first()) else YamlValue(emptyMap<String, Any>())
        }, Duration.ofSeconds(1)) { calls += "joining" }
        return calls.filter { it != "status" }
    }

    @Test
    fun `player joins once, unless they are there`() {
        val title = mapOf("inWorld" to false)
        val inWorld = mapOf("inWorld" to true)
        val lost = mapOf("inWorld" to false, "disconnected" to "Server closed")
        val joined = listOf("server.join 127.0.0.1:1234", "joining")

        assertEquals(emptyList(), join(inWorld))
        assertEquals(joined, join(title, title, inWorld))
        // the server has been restarted
        assertEquals(joined, join(lost, title, inWorld))
        // banned, or asked for a resource pack: the scenario goes on with it
        assertEquals(joined, join(title, title, lost))
        assertEquals(joined, join(title, mapOf("inWorld" to false, "question" to listOf("Yes", "No"))))
        // it never gets there
        assertEquals(joined, join(title))
    }
}
