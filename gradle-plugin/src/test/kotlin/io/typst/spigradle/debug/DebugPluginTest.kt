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

import io.typst.spigradle.writeGroovy
import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

/**
 * The plugins of other projects that are put into the debug server: those in `compileOnly`, and those in `runPaperOnly`.
 */
class DebugPluginTest {
    @TempDir
    lateinit var dir: File
    private val pluginsDir by lazy { dir.resolve("shop/paper/.gradle/spigradle-debug/paper/plugins") }

    @BeforeTest
    fun setup() {
        dir.resolve("settings.gradle").writeGroovy(
            """
            rootProject.name = 'main'
            include 'shop:paper', 'economy:paper', 'bank', 'admin', 'common', 'api', 'plain'
            """.trimIndent()
        )
        // the plugins of a suite often have projects of the same name
        val paper = """
            plugins {
                id 'java'
                id 'io.typst.spigradle.paper'
            }
            version = providers.gradleProperty('v').getOrElse('1.0')
            afterEvaluate { // no server, no client and no download
                ['runPaper', 'runClient', 'downloadPaper', 'downloadClient'].each { name ->
                    tasks.named(name) { task ->
                        def path = task.path
                        task.actions = []
                        task.doLast { println('ran ' + path) }
                    }
                }
                tasks.named('downloadClient') {
                    def file = layout.buildDirectory.file('launch.json')
                    launchFile = file
                    doLast { file.get().asFile.text = '{}' }
                }
            }
            paperRun {
                version = '1.20.1' // needs only Java 17
                eula = true
            }
        """.trimIndent()
        write(
            "shop/paper/build.gradle", """
            $paper
            paper {
                main = 'shop.Main'
                name = 'Shop'
                depend = ['Economy']
            }
            dependencies {
                compileOnly project(':economy:paper')
                compileOnly project(':common')
                compileOnly project(':api')
                compileOnly files('Vault.jar')
                if (!providers.gradleProperty('withoutAdmin').present) {
                    runPaperOnly project(':admin')
                }
                runPaperOnly project(':plain')
                runPaperOnly files('Local.jar')
                // a script shared by all of the projects
                runPaperOnly project(':shop:paper')
                if (providers.gradleProperty('misplaced').present) {
                    runtimeOnly project(':bank')
                    runtimeOnly project(':common')
                }
            }
            tasks.register('printRuntime') {
                def files = sourceSets.main.runtimeClasspath
                doLast { println('runtime: ' + files*.name) }
            }
            """
        )
        write("shop/paper/src/main/java/shop/Main.java", "package shop; class Main { economy.Main economy; }")
        writePluginJar("shop/paper/Vault.jar", "Vault")
        writePluginJar("shop/paper/Local.jar", "Local")
        write(
            "economy/paper/build.gradle", """
            $paper
            paper {
                main = 'economy.Main'
                name = providers.gradleProperty('economy').getOrElse('Economy')
                depend = ['Vault', 'Shop', 'Bank']
            }
            dependencies {
                compileOnly project(':bank')
            }
            // like shadowJar
            def fatJar = tasks.register('fatJar', Jar) {
                archiveClassifier = 'all'
                from sourceSets.main.output
                from('library.txt')
            }
            paperRun {
                jarFile = fatJar.flatMap { it.archiveFile }
            }
            """
        )
        write("economy/paper/library.txt", "library")
        write("economy/paper/src/main/java/economy/Main.java", "package economy; public class Main {}")
        for (name in listOf("bank", "admin")) {
            write("$name/build.gradle", "$paper\npaper { main = 'Main' }")
        }
        // not a plugin
        write("common/build.gradle", "plugins { id 'java-library' }")
        // a library that only uses the extensions
        write("api/build.gradle", "$paper\ntasks.named('generatePaperPluginDescriptor') { enabled = false }")
        // a plugin without Spigradle
        write("plain/build.gradle", "plugins { id 'java-library' }")
        write("plain/src/main/resources/plugin.yml", "name: Plain")
    }

    private fun write(path: String, text: String) {
        dir.resolve(path).apply { parentFile.mkdirs() }.writeText(text.trimIndent())
    }

    private fun writePluginJar(path: String, name: String) {
        ZipOutputStream(dir.resolve(path).apply { parentFile.mkdirs() }.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("plugin.yml"))
            zip.write("name: $name".toByteArray())
        }
    }

    private fun runner(vararg args: String): GradleRunner = GradleRunner.create()
        .withProjectDir(dir)
        .withPluginClasspath()
        .withArguments(*args, "--configuration-cache", "--stacktrace")

    @Test
    fun `plugins of other projects are put into the server`() {
        // e.g. downloaded before it was a project of this build
        writePluginJar("shop/paper/.gradle/spigradle-debug/paper/plugins/economy-old.jar", "Economy")
        val task = ":shop:paper:copyArtifactJar"

        assertContains(runner(task).build().output, "Configuration cache entry stored.")

        val others = setOf("Economy.jar", "Bank.jar", "Admin.jar", "Plain.jar", "Local.jar")
        assertEquals(others + "paper-1.0.jar", pluginsDir.list()!!.toSet())
        ZipFile(pluginsDir.resolve("Economy.jar")).use {
            assertNotNull(it.getEntry("library.txt"), "jarFile of paperRun")
        }
        assertContains(runner(task).build().output, "Reusing configuration cache.")

        runner(task, "-Pv=1.1").build()
        assertEquals(others + "paper-1.1.jar", pluginsDir.list()!!.toSet())
    }

    @Test
    fun `only what the other plugins depend on is prepared`() {
        val result = runner(":shop:paper:preparePluginDependencies").build()

        assertContains(result.output, "Preparing dependencies: [Vault]")
        assertEquals(setOf("Vault.jar"), pluginsDir.list()!!.toSet())
    }

    @Test
    fun `plugins of the same name are rejected`() {
        val result = runner(":shop:paper:copyArtifactJar", "-Peconomy=Shop").buildAndFail()

        assertContains(result.output, "can't have several plugins of the same name 'Shop'")
    }

    @Test
    fun `plugins in runtimeOnly are warned about`() {
        val task = ":shop:paper:copyArtifactJar"
        assertFalse("runtimeOnly" in runner(task).build().output)

        repeat(2) { // also if the configuration cache is reused
            val lines = runner(task, "-Pmisplaced").build().output.lines()
            // not :common, which isn't a plugin
            assertContains(lines.single { "runtimeOnly" in it }, "Use runPaperOnly instead for :bank.")
        }
    }

    @Test
    fun `other plugins aren't in the runtime classpath`() {
        val line = runner(":shop:paper:printRuntime").build().output.lines().single { it.startsWith("runtime: ") }

        // shadowJar would put them into the jar of the plugin
        assertFalse(".jar" in line, line)
    }

    private fun BuildResult.findRan(name: String): List<String> =
        output.lines().filter { it.startsWith("ran ") && it.endsWith(":$name") }.map { it.removePrefix("ran ") }

    @Test
    fun `only the server with all the plugins is started`() {
        repeat(2) { // also if the configuration cache is reused
            val result = runner("runPaper", "runClient").build()

            assertEquals(listOf(":shop:paper:runPaper"), result.findRan("runPaper"))
            assertEquals(listOf(":shop:paper:runClient"), result.findRan("runClient"))
            assertEquals(listOf(":shop:paper:downloadPaper"), result.findRan("downloadPaper"))
        }
        assertEquals(
            setOf("paper-1.0.jar", "Economy.jar", "Bank.jar", "Admin.jar", "Plain.jar", "Local.jar", "Vault.jar"),
            pluginsDir.list()!!.toSet()
        )
        assertFalse(dir.resolve("economy/paper/.gradle/spigradle-debug").exists())
    }

    @Test
    fun `servers requested with their paths are started`() {
        val result = runner(":shop:paper:runPaper", "bank:runPaper").build()

        assertEquals(setOf(":shop:paper:runPaper", ":bank:runPaper"), result.findRan("runPaper").toSet())
        assertEquals(listOf(":bank:runPaper"), runner(":bank:runPaper").build().findRan("runPaper"))
    }

    @Test
    fun `one has to be chosen if no server has all the plugins`() {
        val result = runner("runPaper", "-PwithoutAdmin").buildAndFail()

        assertContains(result.output, "none has the plugins of all the projects: :admin, :api, :bank, :economy:paper, :shop:paper.")
        assertContains(result.output, "Choose one, e.g. ':shop:paper:runPaper', which is without :admin.")
        assertEquals(emptyList(), result.findRan("runPaper"))
    }

    @Test
    fun `works with the oldest supported Gradle`() {
        val result = runner("runPaper", "--parallel").withGradleVersion("9.0.0").build()

        assertEquals(listOf(":shop:paper:runPaper"), result.findRan("runPaper"))

        assertEquals(
            setOf("paper-1.0.jar", "Economy.jar", "Bank.jar", "Admin.jar", "Plain.jar", "Local.jar", "Vault.jar"),
            pluginsDir.list()!!.toSet()
        )
    }
}
