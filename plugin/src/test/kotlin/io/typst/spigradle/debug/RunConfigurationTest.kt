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
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains

class RunConfigurationTest {
    @TempDir
    lateinit var dir: File

    @Test
    fun `projects of the same name have their own run configurations`() {
        listOf("a/plugin", "b/plugin", "other").forEach { dir.resolve(it).mkdirs() }
        dir.resolve("settings.gradle").writeGroovy(
            """
            rootProject.name = 'main'
            include 'a:plugin', 'b:plugin', 'other'
            """.trimIndent()
        )
        dir.resolve("build.gradle").writeGroovy(
            """
            plugins {
                id 'org.jetbrains.gradle.plugin.idea-ext'
                id 'io.typst.spigradle.spigot' apply false
            }
            ['a:plugin', 'b:plugin', 'other'].each { path ->
                project(':' + path) {
                    group = path
                    apply plugin: 'java'
                    apply plugin: 'io.typst.spigradle.spigot'
                }
            }
            tasks.register('printNames') {
                def names = idea.project.settings.runConfigurations.collect { it.name }.sort()
                def debug = idea.project.settings.runConfigurations['DebugPlugin']
                def address = debug.host + ':' + debug.port
                doLast {
                    println(names)
                    println("address of :a:plugin is " + address)
                }
            }
            """.trimIndent()
        )
        // evaluated after the other projects are registered
        dir.resolve("a/plugin/build.gradle").writeGroovy("debugSpigot { jvmDebugPort = 5006 }")
        val result = GradleRunner.create()
            .withProjectDir(dir)
            .withPluginClasspath()
            .withArguments("printNames", "-q", "--stacktrace")
            .build()

        assertContains(
            result.output,
            "[DebugOther, DebugPlugin, DebugPlugin (:b:plugin), RunOther, RunPlugin, RunPlugin (:b:plugin)]"
        )
        assertContains(result.output, "address of :a:plugin is localhost:5006")
    }
}
