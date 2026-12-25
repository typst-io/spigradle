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
package io.typst.spigradle.client

import io.typst.spigradle.debug.DebugExtension
import io.typst.spigradle.spigot.SpigotPlugin
import org.gradle.api.plugins.ExtensionAware
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ClientJavaHomeTest {
    @TempDir
    lateinit var dir: File

    private fun javaHome(name: String, release: String): File =
        dir.resolve(name).apply {
            mkdirs()
            resolve("release").writeText(release)
        }

    @Test
    fun `version is read from the installation`() {
        assertEquals(25, ClientTask.findJavaVersion(javaHome("25", "IMPLEMENTOR=\"x\"\nJAVA_VERSION=\"25\"\n")))
        assertEquals(17, ClientTask.findJavaVersion(javaHome("17", "JAVA_VERSION=\"17.0.9\"\n")))
        assertEquals(8, ClientTask.findJavaVersion(javaHome("8", "JAVA_VERSION=\"1.8.0_402\"\n")))
        assertNull(ClientTask.findJavaVersion(javaHome("unknown", "")))
        assertNull(ClientTask.findJavaVersion(dir.resolve("absent")))
    }

    @Test
    fun `java home of the server is used if it's new enough, whatever javaVersion is`() {
        val project = ProjectBuilder.builder().withProjectDir(dir.resolve("project").apply { mkdirs() }).build()
        project.pluginManager.apply("java")
        project.pluginManager.apply(SpigotPlugin::class.java)
        val debug = project.extensions.getByType(DebugExtension::class.java)
        val home = javaHome("jdk", "JAVA_VERSION=\"25.0.1\"\n")
        debug.javaVersion.set(JavaLanguageVersion.of(17))
        debug.javaHome.set(home)

        val client = (debug as ExtensionAware).extensions.getByType(ClientExtension::class.java)

        assertEquals(home, client.javaHome.get().asFile)
    }
}
