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

import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class GamesTest {
    @TempDir
    lateinit var dir: File

    @Test
    fun `files of Paper are found as its launcher unpacks them`() {
        val jar = dir.resolve("paper.jar")
        fun write(vararg entries: Pair<String, String>) = ZipOutputStream(jar.outputStream()).use { zip ->
            for ((name, text) in entries) {
                zip.putNextEntry(ZipEntry("META-INF/$name"))
                zip.write(text.toByteArray())
            }
        }
        val manifest = "MANIFEST.MF" to "Manifest-Version: 1.0\nEnable-Native-Access: ALL-UNNAMED\nAdd-Opens: java.base/java.lang java.base/java.util\n"
        val lists = arrayOf(
            "main-class" to "org.bukkit.craftbukkit.Main\n",
            "versions.list" to "ab12\t26.1.2\t26.1.2/paper-26.1.2.jar\n",
            "libraries.list" to "cd34\torg.joml:joml:1.10.8\torg/joml/joml-1.10.8.jar\n",
        )
        write(manifest, *lists)
        // it hasn't run yet
        assertNull(PaperFiles.find(jar))

        val files = listOf(dir.resolve("versions/26.1.2/paper-26.1.2.jar"), dir.resolve("libraries/org/joml/joml-1.10.8.jar"))
        files.forEach { it.apply { parentFile.mkdirs() }.writeText("") }
        val options = listOf(
            "--enable-native-access=ALL-UNNAMED",
            "--add-opens=java.base/java.lang=ALL-UNNAMED", "--add-opens=java.base/java.util=ALL-UNNAMED",
        )
        assertEquals(PaperFiles("org.bukkit.craftbukkit.Main", files, options), PaperFiles.find(jar))

        // of an old version, or broken
        write(manifest)
        assertNull(PaperFiles.find(jar))
        jar.writeText("")
        assertNull(PaperFiles.find(jar))
    }

    @Test
    fun `server is restarted if the plugins that the user has put into it change`() {
        assertEquals(emptyList(), Games.describeJars(dir.resolve("plugins")))

        val vault = dir.resolve("plugins/Vault.jar").apply { parentFile.mkdirs() }
        vault.writeText("1.7")
        val before = Games.describeJars(vault.parentFile)
        // what the plugins write themselves
        dir.resolve("plugins/Vault/config.yml").apply { parentFile.mkdirs() }.writeText("")
        dir.resolve("plugins/.paper-remapped").mkdirs()
        assertEquals(before, Games.describeJars(vault.parentFile))

        vault.writeText("1.7.3")
        val updated = Games.describeJars(vault.parentFile)
        assertNotEquals(before, updated)
        dir.resolve("plugins/LuckPerms.jar").writeText("5.5")
        assertNotEquals(updated, Games.describeJars(vault.parentFile))
    }
}
