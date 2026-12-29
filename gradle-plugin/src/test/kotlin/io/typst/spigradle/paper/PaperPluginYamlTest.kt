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

package io.typst.spigradle.paper

import io.typst.spigradle.createDirectories
import io.typst.spigradle.writeGroovy
import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.jar.JarFile
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/**
 * Paper reads only `paper-plugin.yml` from a jar that has both files, so whether it's there decides how the plugin works.
 */
class PaperPluginYamlTest {
    @TempDir
    lateinit var dir: File

    @BeforeTest
    fun setup() {
        dir.resolve("settings.gradle").writeGroovy("rootProject.name = 'main'")
        // what Paper has, without downloading it
        writeClass("org.bukkit.plugin.java", "JavaPlugin", "public abstract class JavaPlugin {}")
        writeClass("io.papermc.paper.plugin.bootstrap", "PluginBootstrap", "public interface PluginBootstrap {}")
        writeClass("io.papermc.paper.plugin.loader", "PluginLoader", "public interface PluginLoader {}")
        writeClass("example", "Main", "public class Main extends org.bukkit.plugin.java.JavaPlugin {}")
        writeClass("example", "Boot", "public class Boot implements io.papermc.paper.plugin.bootstrap.PluginBootstrap {}")
        writeClass("example", "Libs", "public class Libs implements io.papermc.paper.plugin.loader.PluginLoader {}")
    }

    private fun writeClass(packageName: String, name: String, code: String) {
        dir.resolve("src/main/java/${packageName.replace('.', '/')}/$name.java").createDirectories()
            .writeText("package $packageName;\n$code")
    }

    private fun build(paper: String, vararg options: String): BuildResult {
        dir.resolve("build.gradle").writeGroovy(
            """
            plugins {
                id 'java'
                id 'io.typst.spigradle.paper'
            }
            version = '1.0'
            paper {
                $paper
            }
            """.trimIndent()
        )
        return GradleRunner.create().withProjectDir(dir).withPluginClasspath()
            .withArguments(listOf("jar", "--stacktrace") + options).build()
    }

    private fun readJarEntry(name: String): String? = JarFile(dir.resolve("build/libs/main-1.0.jar")).use { jar ->
        jar.getJarEntry(name)?.let { entry -> jar.getInputStream(entry).bufferedReader().readText() }
    }

    @Test
    fun `only plugin yml is generated without the options of paper-plugin yml`() {
        val result = build(
            """
            apiVersion = '1.21'
            depend = ['Vault']
            enableBootstrapper = false
            commands { register('give') { description = 'Give' } }
            """
        )

        assertContains(readJarEntry("plugin.yml")!!, "commands:")
        assertNull(readJarEntry("paper-plugin.yml"))
        assertEquals(TaskOutcome.SKIPPED, result.task(":${PaperPlugin.GENERATE_PAPER_PLUGIN_YAML_TASK_NAME}")?.outcome)
        assertFalse("Paper will ignore" in result.output, result.output)
    }

    @Test
    fun `both files are generated with an option of paper-plugin yml`() {
        val result = build(
            """
            apiVersion = '1.21'
            authors = ['Me']
            depend = ['Vault']
            bootstrapper = 'example.Boot'
            permissions { register('test.foo') { defaults = 'op' } }
            """
        )

        assertEquals(
            """
            main: example.Main
            name: Main
            version: '1.0'
            authors:
            - Me
            api-version: '1.21'
            depend:
            - Vault
            permissions:
              test.foo:
                default: op

            """.trimIndent(), readJarEntry("plugin.yml")?.sortedLikeMap()
        )
        assertEquals(
            """
            name: Main
            version: '1.0'
            authors:
            - Me
            api-version: '1.21'
            permissions:
              test.foo:
                default: op
            bootstrapper: example.Boot
            dependencies:
              server:
                Vault:
                  load: BEFORE
                  required: true
            main: example.Main

            """.trimIndent(), readJarEntry("paper-plugin.yml")
        )
        assertFalse("Paper will ignore" in result.output, result.output)
    }

    // the detected main class comes last in the file
    private fun String.sortedLikeMap(): String = "main: example.Main\n" + replace("main: example.Main\n", "")

    @Test
    fun `each option of paper-plugin yml is enough`() {
        for (option in listOf(
            "loader = 'example.Libs'",
            "enableBootstrapper = true",
            "enableLoader = true",
            "serverDependencies { register('Vault') }",
            "bootstrapDependencies { register('Vault') }",
        )) {
            build("apiVersion = '1.21'\n$option")
            assertContains(readJarEntry("paper-plugin.yml").orEmpty(), "main: example.Main", message = option)
        }
    }

    @Test
    fun `detects the bootstrapper and the loader if they're enabled`() {
        build("apiVersion = '1.21'\nenableBootstrapper = true\nenableLoader = true")

        val yaml = readJarEntry("paper-plugin.yml").orEmpty()
        assertContains(yaml, "bootstrapper: example.Boot")
        assertContains(yaml, "loader: example.Libs")
    }

    @Test
    fun `the file is gone from the jar once its options are removed`() {
        build("apiVersion = '1.21'\nbootstrapper = 'example.Boot'")
        assertContains(readJarEntry("paper-plugin.yml").orEmpty(), "bootstrapper: example.Boot")

        build("apiVersion = '1.21'")
        assertNull(readJarEntry("paper-plugin.yml"))
        assertContains(readJarEntry("plugin.yml").orEmpty(), "main: example.Main")
    }

    @Test
    fun `warns about what Paper ignores`() {
        val result = build(
            """
            apiVersion = '1.21'
            loader = 'example.Libs'
            libraries = ['a:b:1.0']
            commands { register('give') }
            """
        )

        assertContains(result.output, "Paper will ignore commands and libraries")
        // other servers read them
        assertContains(readJarEntry("plugin.yml").orEmpty(), "a:b:1.0")
        assertFalse("a:b:1.0" in readJarEntry("paper-plugin.yml").orEmpty())
    }

    @Test
    fun `configuration cache is reused`() {
        val paper = "apiVersion = '1.21'\nbootstrapper = 'example.Boot'\ncommands { register('give') }"
        assertContains(build(paper, "--configuration-cache").output, "Configuration cache entry stored.")
        assertContains(build(paper, "--configuration-cache").output, "Reusing configuration cache.")
        assertContains(readJarEntry("paper-plugin.yml").orEmpty(), "bootstrapper: example.Boot")
    }
}
