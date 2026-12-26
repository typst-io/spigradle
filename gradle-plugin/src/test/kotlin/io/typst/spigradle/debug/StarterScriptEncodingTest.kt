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
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertTrue

class StarterScriptEncodingTest {
    @TempDir
    lateinit var dir: File

    @Test
    fun `windows script runs a program in a non-ASCII path regardless of the console code page`() {
        assumeTrue("windows" in System.getProperty("os.name").lowercase(), "requires Windows")
        val program = dir.resolve("\uD64D\uAE38\uB3D9/program.bat").apply {
            parentFile.mkdirs()
            writeText("@echo program started\r\n")
        }
        val project = ProjectBuilder.builder().withProjectDir(dir).build()
        project.tasks.register("createScripts", CreateJavaDebugScriptTask::class.java).get().apply {
            dir.set(this@StarterScriptEncodingTest.dir)
            javaPath.set(program.absolutePath)
            jvmArgs.set(emptyList())
            programArgs.set(emptyList())
            jarFile.set("server.jar")
        }.create()

        // 949 is the default code page of Korean Windows
        val emptyInput = dir.resolve("empty-input").apply { writeText("") }
        val process = ProcessBuilder("cmd", "/c", "chcp 949 >nul & .\\starter.bat")
            .directory(dir)
            .redirectErrorStream(true)
            .redirectInput(emptyInput)
            .start()
        val output = process.inputStream.bufferedReader().readText()

        assertTrue(process.waitFor(30, TimeUnit.SECONDS), "the script didn't finish: $output")
        assertContains(output, "program started")
    }
}
