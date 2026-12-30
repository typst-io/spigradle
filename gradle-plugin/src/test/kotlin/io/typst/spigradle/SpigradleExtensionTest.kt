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

package io.typst.spigradle

import io.typst.spigradle.bungee.BungeeBasePlugin
import io.typst.spigradle.bungee.BungeeExtension
import io.typst.spigradle.nukkit.NukkitBasePlugin
import io.typst.spigradle.nukkit.NukkitExtension
import io.typst.spigradle.paper.PaperBasePlugin
import io.typst.spigradle.paper.PaperExtension
import org.gradle.api.Project
import org.gradle.testfixtures.ProjectBuilder
import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

class SpigradleExtensionTest {
    private val root = ProjectBuilder.builder().withName("root").build()
    private val Project.spigradle get() = extensions.getByType(SpigradleExtension::class.java)
    private val Project.paper get() = extensions.getByType(PaperExtension::class.java)
    private val Project.bungee get() = extensions.getByType(BungeeExtension::class.java)
    private val Project.nukkit get() = extensions.getByType(NukkitExtension::class.java)

    private fun createModule(name: String): Project =
        ProjectBuilder.builder().withName(name).withParent(root).build().also {
            for (plugin in listOf(PaperBasePlugin::class, BungeeBasePlugin::class, NukkitBasePlugin::class)) {
                it.pluginManager.apply(plugin.java)
            }
        }

    /** What is written into the files of Paper, BungeeCord and Nukkit. */
    private fun Project.descriptors(): List<Map<String, Any?>> =
        listOf(paper.toMap(), bungee.toMap(), nukkit.toMap()).map { map -> map.filterValues { it != null } }

    @Test
    fun `every platform has what is shared`() {
        val project = createModule("module")
        project.spigradle.apply {
            name.set("Shop")
            version.set("2.0")
            description.set("Sells things")
            authors.set(listOf("Me", "You"))
            depend.set(listOf("LuckPerms"))
            softDepend.set(listOf("ViaVersion"))
        }

        val common = mapOf("name" to "Shop", "version" to "2.0", "description" to "Sells things")
        val bukkit = common + mapOf(
            "authors" to listOf("Me", "You"), "depend" to listOf("LuckPerms"), "softdepend" to listOf("ViaVersion"),
        )
        val bungee = common + mapOf(
            "author" to "Me, You", "depends" to listOf("LuckPerms"), "softDepends" to listOf("ViaVersion"),
        )
        assertEquals(listOf(bukkit, bungee, bukkit), project.descriptors())
    }

    @Test
    fun `platform replaces what is shared`() {
        val project = createModule("module")
        project.paper.depend.set(listOf("Vault"))
        project.bungee.author.set("Other")
        project.spigradle.depend.set(listOf("LuckPerms"))
        project.spigradle.authors.set(listOf("Me"))

        assertEquals(listOf("Vault"), project.paper.depend.get())
        assertEquals(listOf("LuckPerms"), project.bungee.depend.get())
        assertEquals("Other", project.bungee.author.get())
        assertEquals(listOf("Me"), project.paper.authors.get())
    }

    @Test
    fun `defaults of the project stay if nothing is shared`() {
        val project = createModule("my-module")
        project.version = "3.0"

        val expected = mapOf("name" to "MyModule", "version" to "3.0")
        assertEquals(listOf(expected, expected, expected), project.descriptors())
    }

    @Test
    fun `modules inherit what is set in the root project`() {
        root.pluginManager.apply(SpigradleBasePlugin::class.java)
        root.version = "1.0"
        val shop = createModule("shop")
        val economy = createModule("economy")
        root.spigradle.authors.set(listOf("Me")) // also if it's set later
        root.spigradle.depend.set(listOf("LuckPerms"))
        economy.spigradle.depend.set(listOf("Vault"))

        // the root project doesn't set a name, and its own isn't for the modules
        assertEquals("Shop", shop.paper.name.get())
        assertEquals("unspecified", shop.paper.version.get())
        assertEquals(listOf("Me"), shop.paper.authors.get())
        assertEquals(listOf("LuckPerms"), shop.nukkit.depend.get())
        assertEquals(listOf("Vault"), economy.nukkit.depend.get())

        root.spigradle.name.set("Suite")
        assertEquals("Suite", shop.bungee.name.get())
    }

    @Test
    fun `root project shares with a module for each platform in the Kotlin DSL`(@TempDir dir: File) {
        fun write(path: String, text: String) = dir.resolve(path).createDirectories().writeText(text.trimIndent())
        write("settings.gradle.kts", """rootProject.name = "suite"; include("paper", "bungee")""")
        write(
            "build.gradle.kts", """
            plugins { id("io.typst.spigradle.base") }
            spigradle {
                name = "MyPlugin"
                authors = listOf("Me")
                depend = listOf("LuckPerms")
            }
            """
        )
        for (platform in listOf("paper", "bungee")) {
            write(
                "$platform/build.gradle.kts", """
                plugins { java; id("io.typst.spigradle.$platform") }
                version = "1.0"
                $platform { main = "my.Main" }
                """
            )
        }

        repeat(2) { // also if the configuration cache is reused
            GradleRunner.create().withProjectDir(dir).withPluginClasspath()
                .withArguments("processResources", "--configuration-cache", "--stacktrace").build()

            val plugin = dir.resolve("paper/build/resources/main/plugin.yml").readText()
            val bungee = dir.resolve("bungee/build/resources/main/bungee.yml").readText()
            for (text in listOf(plugin, bungee)) {
                assertContains(text, "name: MyPlugin")
                assertContains(text, "- LuckPerms")
            }
            assertContains(plugin, "authors:")
            assertContains(bungee, "author: Me")
        }
    }
}
