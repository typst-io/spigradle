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
package io.typst.spigradle.debug

import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CommandQuoteTest {
    @TempDir
    lateinit var dir: File

    private val java = File(System.getProperty("java.home"), "bin/java").path

    private fun source(name: String, code: String): String =
        dir.resolve("$name.java").apply { writeText("class $name { public static void main(String[] a) { $code } }") }.path

    /**
     * Runs the starter script, which runs a program printing its arguments instead of a server.
     *
     * @return the arguments that the program got after the jar
     */
    private fun runBatchScript(vararg args: String): List<String> {
        val echo = source("Echo", "for (String x : a) System.out.println('[' + x + ']');")
        ProjectBuilder.builder().withProjectDir(dir).build()
            .tasks.register("createScripts", CreateJavaDebugScriptTask::class.java).get().apply {
                dir.set(this@CommandQuoteTest.dir)
                javaPath.set(java)
                jvmArgs.set(listOf(echo))
                jarFile.set("server.jar")
                programArgs.set(args.toList())
            }.create()
        val process = ProcessBuilder("cmd", "/c", ".\\starter.bat")
            .directory(dir)
            .redirectErrorStream(true)
            .redirectInput(dir.resolve("empty-input").apply { writeText("") })
            .start()
        val lines = process.inputStream.bufferedReader().readLines()
        assertTrue(process.waitFor(30, TimeUnit.SECONDS))
        assertEquals(listOf("[-jar]", "[server.jar]"), lines.take(2), "$lines")
        // the rest is the output of `pause`
        return lines.drop(2).take(args.size).map { it.removeSurrounding("[", "]") }
    }

    @EnabledOnOs(OS.WINDOWS)
    @Test
    fun `batch script passes every argument as it is and runs nothing else`() {
        val args = arrayOf(
            "nogui",
            "with space",
            "-Dpath=C:\\dir with space\\",
            "a&b|c<d>e(f)^g",
            "%PATH% 100%",
            "say \"hi\"",
            "foo\"&echo injected&\"",
            "a\"b & echo injected",
            "\"%PATH%\" ^ & | < > ( )",
            "back\\\"slash",
            "after a quote & echo injected",
        )
        assertEquals(args.toList(), runBatchScript(*args))
    }

    @EnabledOnOs(OS.WINDOWS)
    @Test
    fun `line break in an argument doesn't run another command`() {
        assertEquals(
            listOf("a echo injected", "b echo injected", "last"),
            runBatchScript("a\r\necho injected", "b\necho injected", "last")
        )
    }

    @Test
    fun `usual arguments are only quoted in a batch script`() {
        assertEquals("\"-Xmx2G\"", batchQuote("-Xmx2G"))
        assertEquals("\"C:\\Program Files (x86)\\java\"", batchQuote("C:\\Program Files (x86)\\java"))
    }

    @Test
    fun `quotes for a POSIX shell and AppleScript`() {
        assertEquals("'a b'", shellQuote("a b"))
        assertEquals("'it'\\''s \$HOME'", shellQuote("it's \$HOME"))
        assertEquals("\"say \\\"hi\\\" \\\\\"", appleScriptQuote("say \"hi\" \\"))
    }

    @Test
    fun `script is started without its path`() {
        assertEquals(
            listOf("cmd", "/c", "start", "\"plugin\"", "/D", "\"C:\\a & b (1)\"", ".\\starter.bat"),
            DebugTask.windowsTerminalCommand("plugin", "C:\\a & b (1)")
        )
    }

    @Test
    fun `terminal gets the quoted path of the script`() {
        val command = "cd '/it'\\''s' && '/it'\\''s/starter'"
        for (terminal in listOf("gnome-terminal", "konsole", "xterm", "x-terminal-emulator")) {
            val terminalCommand = DebugTask.findAvailableTerminal("/it's", "/it's/starter") { it == terminal }
            assertEquals(terminal, terminalCommand?.first())
            assertEquals(command, terminalCommand?.last()?.removeSuffix("; exec bash"))
        }
        assertEquals(null, DebugTask.findAvailableTerminal("/", "/starter") { false })
    }

    @Test
    fun `process with a long output ends and its beginning is kept`() {
        val flood = source("Flood", "System.out.println(\"cause\"); for (int i = 0; i < 100000; i++) System.out.println(i); System.exit(3);")
        val process = ProcessBuilder(java, flood).redirectErrorStream(true).start()
        val output = ProcessOutput(process)
        assertTrue(process.waitFor(30, TimeUnit.SECONDS))
        assertEquals(3, process.exitValue())
        assertContains(output.read(), "cause")
        assertTrue(output.read().length <= 8192)
    }
}
