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

package io.typst.spigradle.core.client

import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ClientCommandTest {
    @TempDir
    lateinit var dir: File

    @Test
    fun `arguments of the user override the defaults`() {
        val launch = ClientLaunch(
            "Main", listOf("a.jar", "b.jar"), listOf("mod.jar"),
            listOf("-Djava.library.path=\${natives_directory}"), "assets", "26"
        )
        val mod = dir.resolve("mods/scenario-fabric.jar")
        val args = ClientCommand.createArgs(launch, "26.1.2", dir, mod, listOf("-Ddevauth.enabled=false"), false)

        assertContains(args, "-Djava.library.path=${dir.resolve("natives").absolutePath}")
        assertTrue(args.indexOf("-Ddevauth.enabled=true") < args.indexOf("-Ddevauth.enabled=false"))
        assertTrue(args.indexOf("-Ddevauth.enabled=false") < args.indexOf("Main"))
        assertEquals("a.jar${File.pathSeparator}b.jar", args[args.indexOf("-cp") + 1])
        assertEquals("26.1.2", args[args.indexOf("--version") + 1])
        assertContains(args, "-Dfabric.addMods=mod.jar${File.pathSeparator}${mod.absolutePath}")
    }

    @Test
    fun `client starts without the mod of Spigradle`() {
        val launch = ClientLaunch("Main", listOf("a.jar"), listOf("mod.jar"), emptyList(), "assets", "26")
        val args = ClientCommand.createArgs(launch, "26.1.2", dir, null, emptyList(), false)

        assertContains(args, "-Dfabric.addMods=mod.jar")
    }

    @Test
    fun `only a client that nobody sees is limited to the fast compiler`() {
        val launch = ClientLaunch("Main", listOf("a.jar"), listOf("mod.jar"), emptyList(), "assets", "26")
        val limits = listOf(true, false).map { hidden ->
            ClientCommand.createArgs(launch, "26.1.2", dir, null, emptyList(), hidden).count { "TieredStopAtLevel" in it }
        }

        assertEquals(listOf(1, 0), limits)
    }

    @Test
    fun `first account of DevAuth is selected unless the user selected one`() {
        val config = dir.resolve("config.toml")
        val initial = listOf("-Ddevauth.enabled=true", "-Ddevauth.account=main")
        assertEquals(initial, DevAuth.createJvmArgs(config))

        config.writeText("#defaultAccount = \"main\"\n[accounts.main]\ntype = \"microsoft\"\n")
        assertEquals(initial, DevAuth.createJvmArgs(config))

        config.writeText("defaultAccount = \"alt\"\n[accounts.alt]\ntype = \"microsoft\"\n")
        assertEquals(listOf("-Ddevauth.enabled=true"), DevAuth.createJvmArgs(config))
    }

    @Test
    fun `java reads the quoted arguments as they were`() {
        val charset = ClientCommand.launcherCharset()
        val args = listOf(
            "C:\\Program Files\\x\\", "a \"b\" c", "= leading and trailing ", "#not-a-comment", "two\r\nlines\\n"
        ) + listOf("한글", "é").filter { charset.newEncoder().canEncode(it) }
        val source = dir.resolve("Echo.java").apply {
            writeText("class Echo { public static void main(String[] a) { for (String x : a) for (char c : (x + '\\0').toCharArray()) System.out.println((int) c); } }")
        }
        val argsFile = dir.resolve("java.args")
        argsFile.writeText(
            (listOf(source.absolutePath) + args).joinToString("\n") { ClientCommand.quoteJavaArg(it) }, charset
        )
        val process = ProcessBuilder(
            File(System.getProperty("java.home"), "bin/java").path, "@${argsFile.absolutePath}"
        ).redirectErrorStream(true).start()

        // as numbers, since the encoding of the output may differ
        val output = process.inputStream.bufferedReader().readLines().map { it.toInt().toChar() }.joinToString("")
        assertEquals(args, output.split('\u0000').dropLast(1))
    }
}
