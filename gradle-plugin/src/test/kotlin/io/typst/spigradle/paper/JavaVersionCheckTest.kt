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

import io.typst.spigradle.writeGroovy
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

class JavaVersionCheckTest {
    @TempDir
    lateinit var dir: File

    @BeforeTest
    fun setup() {
        dir.resolve("settings.gradle").writeGroovy("rootProject.name = 'main'")
        dir.resolve("build.gradle").writeGroovy(
            """
            plugins {
                id 'java'
                id 'io.typst.spigradle.spigot'
            }
            debugSpigot {
                version = minecraft
                javaVersion = JavaLanguageVersion.of(java as int)
            }
            """.trimIndent()
        )
    }

    private fun runner(minecraft: String, java: Int): GradleRunner = GradleRunner.create()
        .withProjectDir(dir)
        .withPluginClasspath()
        .withArguments("preparePluginDependencies", "-Pminecraft=$minecraft", "-Pjava=$java")

    @Test
    fun `checks again when only the Java version changes`() {
        val first = runner("1.21.8", 21).build()
        assertEquals(TaskOutcome.SUCCESS, first.task(":preparePluginDependencies")?.outcome)

        val second = runner("1.21.8", 17).buildAndFail()
        assertContains(second.output, "Paper 1.21.8 requires at least Java 21")
    }

    @Test
    fun `newer Java home is enough`() {
        val javaHome = dir.resolve("jdk").apply { mkdirs() }
        javaHome.resolve("release").writeText("JAVA_VERSION=\"25.0.1\"\n")
        dir.resolve("build.gradle").appendText("\ndebugSpigot.javaHome = file('jdk')\n")

        val result = runner("26.1.2", 21).build()
        assertEquals(TaskOutcome.SUCCESS, result.task(":preparePluginDependencies")?.outcome)

        javaHome.resolve("release").writeText("JAVA_VERSION=\"21.0.1\"\n")
        assertContains(runner("26.1.2", 21).buildAndFail().output, "Paper 26.1.2 requires at least Java 25")
    }

    @Test
    fun `suggests the required Java version`() {
        val result = runner("26.4-rc-2", 21).buildAndFail()

        assertContains(result.output, "Paper 26.4-rc-2 requires at least Java 25")
        assertContains(result.output, "JavaLanguageVersion.of(25)")
        assertContains(result.output, "kotlin.jvmToolchain(25)")
    }
}
