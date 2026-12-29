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

package io.typst.spigradle.intellij

import io.typst.spigradle.intellij.versions.MavenCoordinate
import io.typst.spigradle.intellij.wizard.Language
import io.typst.spigradle.intellij.wizard.Platform
import io.typst.spigradle.intellij.wizard.SpigradleProjectModel
import io.typst.spigradle.intellij.wizard.SpigradleProjectTemplate
import io.typst.spigradle.intellij.wizard.TypstLibrary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpigradleProjectTemplateTest {
    private fun model(
        platform: Platform = Platform.PAPER,
        language: Language = Language.KOTLIN,
        version: String = "26.4.1",
        paperApi: MavenCoordinate? = MavenCoordinate("io.papermc.paper", "paper-api", "26.4.1.build.74-alpha"),
        libraries: Map<TypstLibrary, String> = mapOf(TypstLibrary.COMMAND to "3.2.0", TypstLibrary.VIEW to "11.0.1"),
        debug: Boolean = true,
        java: Int = 25,
    ) = SpigradleProjectModel(
        projectName = "hello-plugin",
        groupId = "com.example",
        artifactId = "hello-plugin",
        version = "1.0.0",
        platform = platform,
        platformVersion = version,
        paperApi = paperApi,
        javaVersion = java,
        spigradleVersion = "4.1.2",
        catalogVersion = "1.1.1",
        commonCatalogVersion = "1.1.0",
        language = language,
        kotlinVersion = "2.4.20",
        mainClass = "com.example.hello.HelloPlugin",
        description = "Says \"hello\" \$name",
        authors = listOf("Alice", "Bob"),
        website = "https://example.com",
        depend = listOf("Vault"),
        softDepend = emptyList(),
        apiVersion = "26.4",
        libraries = libraries,
        kotlinxSerializationVersion = "1.11.0",
        debugServer = debug,
        acceptEula = true,
        sampleCode = true,
        ideaExtVersion = "1.4.1",
        foojayVersion = "1.0.0",
        shadowVersion = "9.3.0",
    )

    @Test
    fun `paper kotlin project uses catalogs with the picked versions`() {
        val files = SpigradleProjectTemplate.render(model())
        val settings = files.getValue("settings.gradle.kts")
        assertTrue(settings, settings.contains("io.typst:spigot-catalog:1.1.1"))
        assertTrue(settings, settings.contains("version(\"spigradle\", \"4.1.2\")"))
        assertTrue(settings, settings.contains("version(\"spigot-api\", \"26.4.1.build.74-alpha\")"))
        assertTrue(settings, settings.contains("io.typst:common-catalog:1.1.0"))
        assertTrue(settings, settings.contains("rootProject.name = \"hello-plugin\""))

        val build = files.getValue("build.gradle.kts")
        assertTrue(build, build.contains("alias(spigots.plugins.spigot)"))
        assertTrue(build, build.contains("compileOnly(spigots.paper.api)"))
        assertTrue(build, build.contains("debugSpigot"))
        assertTrue(build, build.contains("jvmToolchain(25)"))
        assertTrue(build, build.contains("apiVersion"))
        assertTrue(build, build.contains("\"Vault\""))
        // Strings from the wizard are escaped for Kotlin.
        assertTrue(build, build.contains("Says \\\"hello\\\" \\\$name"))
        assertFalse(build, build.contains("shadowJar"))

        assertTrue(files.keys.toString(), files.keys.any { it.endsWith("HelloPlugin.kt") })
        assertTrue(files.keys.toString(), files.keys.any { it.endsWith("MenuView.kt") })
    }

    /** Writes the generated projects to `build/template-samples` so they can be built by hand. */
    @Test
    fun `write samples`() {
        val samples = mapOf(
            "paper-kotlin" to model(),
            "paper-java" to model(language = Language.JAVA),
            "bungee-kotlin" to model(platform = Platform.BUNGEECORD, version = "1.21-R0.4", paperApi = null, libraries = emptyMap(), debug = false),
            "nukkit-java" to model(platform = Platform.NUKKIT, language = Language.JAVA, version = "1.0-SNAPSHOT", paperApi = null, libraries = emptyMap(), debug = false),
        )
        for ((name, sample) in samples) {
            val dir = java.io.File("build/template-samples/$name")
            dir.deleteRecursively()
            for ((path, content) in SpigradleProjectTemplate.render(sample)) {
                val file = dir.resolve(path)
                file.parentFile.mkdirs()
                file.writeText(content)
            }
        }
    }

    @Test
    fun `paper java project`() {
        val files = SpigradleProjectTemplate.render(model(language = Language.JAVA))
        val build = files.getValue("build.gradle.kts")
        assertTrue(build, build.contains("java"))
        assertTrue(build, build.contains("io.typst:view-bukkit:11.0.1"))
        assertTrue(build, build.contains("io.typst:command-bukkit:3.2.0"))
        val main = files.entries.single { it.key.endsWith("HelloPlugin.java") }.value
        assertTrue(main, main.contains("package com.example.hello;"))
        assertTrue(main, main.contains("extends JavaPlugin"))
        assertEquals("src/main/java/com/example/hello/HelloPlugin.java", SpigradleProjectTemplate.mainClassPath(model(language = Language.JAVA)))
    }

    @Test
    fun `old java has no junit`() {
        val build = SpigradleProjectTemplate.render(model(language = Language.JAVA, java = 16)).getValue("build.gradle.kts")
        assertFalse(build, build.contains("junit", ignoreCase = true))
        assertFalse(build, build.contains("tasks.test"))
        assertTrue(build, build.contains("JavaLanguageVersion.of(16)"))
        val newer = SpigradleProjectTemplate.render(model(language = Language.JAVA, java = 17)).getValue("build.gradle.kts")
        assertTrue(newer, newer.contains("testImplementation(commons.junit.jupiter)") && newer.contains("useJUnitPlatform()"))
    }

    @Test
    fun `bungee kotlin shades the standard library`() {
        val files = SpigradleProjectTemplate.render(
            model(platform = Platform.BUNGEECORD, version = "1.21-R0.4", paperApi = null, libraries = emptyMap(), debug = false)
        )
        val build = files.getValue("build.gradle.kts")
        assertTrue(build, build.contains("alias(bungees.plugins.bungee)"))
        assertTrue(build, build.contains("shadowJar"))
        assertTrue(build, build.contains("relocate"))
        assertFalse(build, build.contains("debugSpigot"))
        val main = files.entries.single { it.key.endsWith("HelloPlugin.kt") }.value
        assertTrue(main, main.contains("net.md_5.bungee.api.plugin.Plugin"))
    }

    @Test
    fun `nukkit java project`() {
        val files = SpigradleProjectTemplate.render(
            model(platform = Platform.NUKKIT, language = Language.JAVA, version = "1.0-SNAPSHOT", paperApi = null, libraries = emptyMap(), debug = false)
        )
        val build = files.getValue("build.gradle.kts")
        assertTrue(build, build.contains("alias(nukkits.plugins.nukkit)"))
        assertTrue(build, build.contains("nukkitX()"))
        val main = files.entries.single { it.key.endsWith("HelloPlugin.java") }.value
        assertTrue(main, main.contains("extends PluginBase"))
    }
}
