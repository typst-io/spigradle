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

package io.typst.spigradle.docs

import io.typst.spigradle.catalog.CommonVersions
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.UntrackedTask
import java.io.File
import java.util.Properties

abstract class DocVersionsTask : DefaultTask() {
    init {
        group = "spigradle build"
    }

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val docs: ConfigurableFileCollection

    /**
     * `gradle.properties`. It's read when the task runs, since `updateCatalogVersion` may have changed it in the same build.
     */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val propertiesFile: RegularFileProperty

    @get:Input
    abstract val gradleVersion: Property<String>

    @get:Input
    abstract val ideaExtVersion: Property<String>

    @get:Internal
    abstract val rootDir: DirectoryProperty

    protected fun readVersions(): DocVersions {
        val properties = propertiesFile.get().asFile.reader().use { Properties().apply { load(it) } }
        fun read(name: String): String =
            properties.getProperty(name) ?: throw GradleException("${propertiesFile.get()} has no $name")
        val catalogs = listOf("paper", "bungee", "nukkit", "common")
            .map { DocVersion.ofModule("io.typst:$it-catalog", read("catalog.$it.version")) }
        val plugins = listOf("base", "paper", "bungee", "nukkit")
            .map { DocVersion.ofPlugin("io.typst.spigradle.$it", read("spigradle.version")) }
        return DocVersions(
            catalogs + plugins + listOf(
                DocVersion.ofPlugin("org.jetbrains.gradle.plugin.idea-ext", ideaExtVersion.get()),
                DocVersion.ofPlugin("com.gradleup.shadow", CommonVersions.SHADOW_JAR.version.version),
                DocVersion("Gradle", "--gradle-version ", gradleVersion.get()),
            )
        )
    }

    protected fun nameOf(file: File): String = file.relativeTo(rootDir.get().asFile).invariantSeparatorsPath
}

/**
 * Replaces the versions in the docs in place, so the docs are their own source.
 */
@UntrackedTask(because = "It writes into its inputs")
abstract class UpdateDocVersionsTask : DocVersionsTask() {
    init {
        description = "Updates the versions in README.md and docs"
    }

    @TaskAction
    fun update() {
        val versions = readVersions()
        for (file in docs) {
            val text = file.readText()
            val updated = versions.update(text)
            if (updated != text) {
                file.writeText(updated)
                logger.lifecycle("Updated ${nameOf(file)}")
            }
        }
    }
}

@UntrackedTask(because = "It's as fast as finding out whether it has to run")
abstract class CheckDocVersionsTask : DocVersionsTask() {
    init {
        description = "Checks that README.md and docs have the versions of this build"
    }

    @TaskAction
    fun check() {
        val problems = readVersions()
            .check(docs.files.associate { nameOf(it) to it.readText() }, historical = setOf("docs/migration.md"))
        if (problems.isNotEmpty()) {
            throw GradleException(
                "The versions in the docs are wrong. Run `./gradlew updateDocVersions` for the outdated ones:\n" +
                        problems.joinToString("\n") { "- $it" }
            )
        }
    }
}
