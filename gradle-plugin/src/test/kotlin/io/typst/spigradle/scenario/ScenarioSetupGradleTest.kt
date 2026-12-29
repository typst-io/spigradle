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

package io.typst.spigradle.scenario

import io.typst.spigradle.createDirectories
import io.typst.spigradle.writeGroovy
import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ScenarioSetupGradleTest {
    @TempDir
    lateinit var dir: File

    private val pluginJar = ".gradle/spigradle-debug/paper/plugins/scenario-paper.jar"
    private val sdkJar = ".gradle/scenario/sdk.jar"
    private val options = ".gradle/scenario/options"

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
                    client {
                        // Java 25 may not be installed
                        javaHome = debugSpigot.javaHome
                    }
                }
                // not the one of who runs the tests
                setupScenario {
                    homeDir = rootProject.file('home')
                }
                """.trimIndent()
            )
        }
    }

    // the tests run with an older one
    private val javaBin = File(System.getProperty("spigradle.test.scenario.java"), "bin")

    private fun runner(vararg args: String, path: String = javaBin.path): GradleRunner = GradleRunner.create()
        .withProjectDir(dir)
        .withPluginClasspath()
        .withEnvironment(System.getenv().filterKeys { !it.equals("PATH", ignoreCase = true) } + ("PATH" to path))
        .withArguments(*args, "--configuration-cache", "--stacktrace")

    private fun build(vararg args: String): BuildResult = runner(*args).build().also { println(it.output) }

    /**
     * The skills that are in the project, with the paths of their files.
     */
    private fun skills(): Set<String> = listOf(".claude", ".agents").flatMap { dir.resolve(it).walk() }
        .filter { it.isFile }.map { it.relativeTo(dir).invariantSeparatorsPath }.toSet()

    @Test
    fun `sets up a project once`() {
        val first = build(":setupScenario")
        assertContains(first.output, "Configuration cache entry stored.")
        assertEquals(listOf(":setupScenario"), first.tasks.map { it.path })
        assertContains(first.output, "Restart the AI tool")
        assertContains(first.output, "./gradlew debugMain")
        assertTrue(dir.resolve(pluginJar).isFile)
        assertEquals(setOf(".claude/skills/scenario/SKILL.md"), skills())

        val skill = dir.resolve(".claude/skills/scenario/SKILL.md").readText()
        assertContains(skill, "name: scenario\n")
        assertContains(skill, "Run it in the top folder of the project:")
        assertContains(skill, "`./gradlew debugMain`")
        assertContains(skill, "`./gradlew runClient --hidden`")
        assertFalse(Regex("<<[a-z-]+>>").containsMatchIn(skill), skill)

        val files = listOf(".claude/skills/scenario/SKILL.md", sdkJar, pluginJar).map { dir.resolve(it) }
        files.forEach { it.setLastModified(1_000_000) }
        val second = build(":setupScenario")
        assertContains(second.output, "Reusing configuration cache.")
        assertFalse("Restart the AI tool" in second.output)
        assertEquals(listOf(1_000_000L), files.map { it.lastModified() }.distinct())
        // it isn't added again
        assertEquals(1, dir.resolve(options).readLines().count { "AOTCache" in it })
    }

    @Test
    fun `each project of a build has its own skill`() {
        val result = build("setupScenario", "--parallel")
        assertContains(result.output, "cd sub && ../gradlew debugSub")
        assertEquals(setOf(".claude/skills/scenario/SKILL.md", ".claude/skills/scenario-sub/SKILL.md"), skills())
        val skill = dir.resolve(".claude/skills/scenario-sub/SKILL.md").readText()
        assertContains(skill, "name: scenario-sub\n")
        assertContains(skill, "Run it in the folder `sub` of the project:")
        assertContains(skill, "`../gradlew debugSub`")
        for (file in listOf(pluginJar, sdkJar, options)) {
            assertTrue(dir.resolve("sub/$file").isFile, file)
        }
    }

    @Test
    fun `installs the skill for every tool that has been used`() {
        dir.resolve("home/.claude").mkdirs()
        dir.resolve("home/.codex").mkdirs()
        build(":setupScenario")
        assertEquals(setOf(".claude/skills/scenario/SKILL.md", ".agents/skills/scenario/SKILL.md"), skills())
    }

    @Test
    fun `installs the skill only for the chosen tools`() {
        dir.resolve("home/.claude").mkdirs()
        // both look for it in the same directory
        val result = build(":setupScenario", "--agent=codex", "--agent=antigravity")
        assertEquals(setOf(".agents/skills/scenario/SKILL.md"), skills())
        assertEquals(1, result.output.lines().count { it.startsWith("Wrote") && "SKILL.md" in it })
    }

    @Test
    fun `unknown tool is refused with the known ones`() {
        val result = runner(":setupScenario", "--agent=cursor").buildAndFail()
        assertContains(result.output, "CLAUDE, CODEX, ANTIGRAVITY")
        assertFalse(dir.resolve(pluginJar).exists())
    }

    @Test
    fun `works with an old version of Gradle`() {
        runner("setupScenario", "--agent=claude", "--agent=codex", "--parallel").withGradleVersion("8.14.3").build()
        assertEquals(4, skills().size)
    }

    @Test
    fun `the command of the skill runs the SDK`() {
        build("setupScenario")
        // Codex shows the skill of each project, so the command has to fit its folder
        for (path in listOf("scenario" to dir, "scenario-sub" to dir.resolve("sub"))) {
            val skill = dir.resolve(".claude/skills/${path.first}/SKILL.md").readText()
            val command = skill.lines().first { it.startsWith("java -XX:") }.substringBefore(" <").split(" ")
            val process = ProcessBuilder(listOf(File(javaBin, command[0]).path) + command.drop(1) + "-")
                .directory(path.second).redirectErrorStream(true).start()
            process.outputStream.use { it.write("check(1, 1);".toByteArray()) }
            val output = process.inputStream.readAllBytes().decodeToString()
            assertTrue(process.waitFor(30, TimeUnit.SECONDS))
            // it doesn't need a game. The options are valid, or Java would print an error
            assertTrue(Regex("PASSED  \\d+\\.\\d s\\R").matches(output), output)
            assertEquals(0, process.exitValue())
        }
    }

    @Test
    fun `tells if Java is missing or too old`() {
        for (bin in listOf(dir.resolve("empty"), File(System.getProperty("java.home"), "bin"))) {
            val result = runner(":setupScenario", path = bin.path).build()
            assertContains(result.output, "they need `java` 25 or higher in PATH: ")
            assertFalse("AOTCache" in dir.resolve(options).readText())
            // it only takes another Java
            assertEquals(setOf(".claude/skills/scenario/SKILL.md"), skills())
        }
    }

    @Test
    fun `debug server starts after the setup only if both are requested`() {
        val both = build(":debugMain", ":setupScenario", "--dry-run").tasksInOrder()
        for (name in listOf(":copyArtifactJar", ":preparePluginDependencies", ":debugMain")) {
            assertContains(both, name)
            assertTrue(both.indexOf(":setupScenario") < both.indexOf(name), name)
        }
        assertFalse(":setupScenario" in build(":debugMain", ":runClient", "--dry-run").tasksInOrder())
    }

    @Test
    fun `names of the skills only have the characters that every tool allows`() {
        assertEquals("scenario", ScenarioSetupTask.createSkillName(":"))
        assertEquals("scenario-games-shop-v2", ScenarioSetupTask.createSkillName(":games:Shop_v2"))
        assertTrue(Regex("scenario-[0-9a-f]+").matches(ScenarioSetupTask.createSkillName(":상점")))
        val long = ScenarioSetupTask.createSkillName(":" + "a-".repeat(50))
        assertTrue(long.length <= 64 && !long.endsWith("-"), long)
    }

    private fun BuildResult.tasksInOrder(): List<String> =
        output.lines().filter { it.endsWith(" SKIPPED") }.map { it.removeSuffix(" SKIPPED") }
}
