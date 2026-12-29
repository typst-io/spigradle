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
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.RandomAccessFile
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

/**
 * The tasks that write into the folder of the debug server, which is full of the files of others.
 */
class DebugServerFilesTest {
    @TempDir
    lateinit var dir: File
    private val serverDir by lazy { dir.resolve(".gradle/spigradle-debug/paper") }

    @BeforeTest
    fun setup() {
        dir.resolve("settings.gradle").writeGroovy("rootProject.name = 'main'")
        dir.resolve("build.gradle").writeGroovy(
            """
            plugins {
                id 'java'
                id 'io.typst.spigradle.spigot'
            }
            version = providers.gradleProperty('v').getOrElse('1.0')
            spigot {
                main = 'Main'
            }
            debugSpigot {
                version = '1.20.1' // needs only Java 17
                eula = providers.gradleProperty('eula').getOrElse('true').toBoolean()
            }
            """.trimIndent()
        )
        dir.resolve("src/main/java/Main.java").apply { parentFile.mkdirs() }.writeText("public class Main {}")
    }

    private fun runner(vararg args: String): GradleRunner = GradleRunner.create()
        .withProjectDir(dir)
        .withPluginClasspath()
        .withArguments(*args, "--stacktrace")

    @Test
    fun `files that a running server has locked don't matter`() {
        val tasks = listOf("copyArtifactJar", "createJavaDebugScript", "preparePluginDependencies")
        // the world, and the database of a plugin
        val locked = listOf("world/session.lock", "plugins/Perms/data.db").map { path ->
            val file = serverDir.resolve(path).apply { parentFile.mkdirs() }
            RandomAccessFile(file, "rw").apply {
                writeBytes("locked")
                channel.lock()
            }
        }
        try {
            val result = runner(*tasks.toTypedArray()).build()
            for (task in tasks) {
                assertEquals(TaskOutcome.SUCCESS, result.task(":$task")?.outcome, task)
            }
        } finally {
            locked.forEach { it.close() }
        }
        // it's still tracked
        assertEquals(TaskOutcome.UP_TO_DATE, runner("createJavaDebugScript").build().task(":createJavaDebugScript")?.outcome)
    }

    @Test
    fun `jar of the last version is replaced`() {
        runner("copyArtifactJar", "-Pv=1.0").build()
        serverDir.resolve("plugins/other.jar").writeText("mine")
        runner("copyArtifactJar", "-Pv=1.1").build()

        assertEquals(setOf("main-1.1.jar", "other.jar"), serverDir.resolve("plugins").list()!!.toSet())
    }

    @Test
    fun `EULA can be accepted in the file of the server`() {
        assertContains(runner("copyArtifactJar", "-Peula=false").buildAndFail().output, "Please set 'eula.set(true)'")

        val eulaTxt = serverDir.resolve("eula.txt").apply { parentFile.mkdirs() }
        eulaTxt.writeText("# mine\neula=true\n")
        runner("copyArtifactJar", "-Peula=false").build()
        runner("copyArtifactJar", "-Peula=true").build()
        assertEquals("# mine\neula=true\n", eulaTxt.readText())
    }
}
