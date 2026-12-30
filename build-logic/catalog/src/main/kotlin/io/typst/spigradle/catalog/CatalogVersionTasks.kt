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

package io.typst.spigradle.catalog

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.UntrackedTask
import java.io.IOException

/**
 * Lets only one task at a time change `gradle.properties`, which has the versions of all the catalogs.
 */
abstract class GradlePropertiesLock : BuildService<BuildServiceParameters.None>

abstract class CatalogVersionTask : DefaultTask() {
    init {
        group = "publishing"
    }

    /**
     * The TOML file that would be published.
     */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val catalogFile: RegularFileProperty

    @get:Input
    abstract val groupId: Property<String>

    @get:Input
    abstract val artifactId: Property<String>

    /**
     * The name of the property in `gradle.properties` that has the version.
     */
    @get:Input
    abstract val propertyName: Property<String>

    /**
     * The Maven repository that users get the catalogs from.
     */
    @get:Input
    abstract val repository: Property<String>

    protected fun findVersion(current: String): CatalogVersion {
        val content = CatalogContent.parse(catalogFile.get().asFile.readText())
        val published = tryRead { MavenRepositoryReader(repository.get()).findCatalog(groupId.get(), artifactId.get(), current) }
        return CatalogVersion.find(current, content, published)
    }

    protected fun <A> tryRead(read: () -> A): A = try {
        read()
    } catch (e: IOException) {
        throw GradleException("Couldn't tell whether ${artifactId.get()} has the right version: $e", e)
    }
}

/**
 * Writes the version that the catalog has to be published with next into `gradle.properties`. The version stays if nothing
 * has changed since the newest release, so it can run at any time.
 */
@UntrackedTask(because = "It depends on what is published")
abstract class UpdateCatalogVersionTask : CatalogVersionTask() {
    init {
        description = "Updates the version of the catalog in gradle.properties if its content differs from the published one"
    }

    @get:Internal
    abstract val propertiesFile: RegularFileProperty

    @TaskAction
    fun update() {
        val file = propertiesFile.get().asFile
        val name = propertyName.get()
        val text = file.readText()
        val line = Regex("(?m)^${Regex.escape(name)}=([^\\r\\n]*)").findAll(text).toList().singleOrNull()
            ?: throw GradleException("$file has to have exactly one $name")
        val current = line.groupValues[1].trim()
        val version = findVersion(current)
        if (version.version.toString() == current) {
            logger.lifecycle("$name stays $current: ${version.reason}")
            return
        }
        file.writeText(text.replaceRange(line.range, "$name=${version.version}"))
        logger.lifecycle("$name: $current -> ${version.version}, since ${version.reason}")
    }
}

/**
 * Fails if the catalog would be published with the wrong version, or if nobody could use it.
 */
@UntrackedTask(because = "It depends on what is published")
abstract class CheckCatalogVersionTask : CatalogVersionTask() {
    init {
        description = "Checks that the version of the catalog fits what has changed since the published one"
    }

    /**
     * The version that would be published.
     */
    @get:Input
    abstract val catalogVersion: Property<String>

    /**
     * The Maven repository that users get the Gradle plugins from.
     */
    @get:Input
    abstract val pluginRepository: Property<String>

    /**
     * Contains [NEEDED] if the catalog has to be published.
     */
    @get:OutputFile
    abstract val resultFile: RegularFileProperty

    @TaskAction
    fun check() {
        val current = catalogVersion.get()
        val version = findVersion(current)
        if (version.version.toString() != current) {
            throw GradleException(
                "${artifactId.get()} $current can't be published: ${version.reason}, so it has to be ${version.version}. " +
                        "Run `./gradlew updateVersions` and commit the changes"
            )
        }
        if (!version.isPublished) {
            val missing = tryRead { findMissingPlugins() }
            if (missing.isNotEmpty()) {
                throw GradleException(
                    "${artifactId.get()} $current can't be published: nobody can get ${missing.joinToString()} yet. " +
                            "Publish the Gradle plugin first: `./gradlew :gradle-plugin:publishPlugins`"
                )
            }
        }
        resultFile.get().asFile.writeText(if (version.isPublished) "" else NEEDED)
        logger.lifecycle("${artifactId.get()} $current is right: ${version.reason}")
    }

    /**
     * The plugins of this repository that the catalog has, but the Gradle Plugin Portal doesn't.
     */
    private fun findMissingPlugins(): List<String> {
        val content = CatalogContent.parse(catalogFile.get().asFile.readText())
        val version = content.versions[CatalogContent.SPIGRADLE] ?: return emptyList()
        val reader = MavenRepositoryReader(pluginRepository.get())
        return content.plugins.values.filter { it["version.ref"] == CatalogContent.SPIGRADLE }.mapNotNull { it["id"] }
            .filter { !reader.hasPlugin(it, version) }.map { "$it $version" }
    }

    companion object {
        const val NEEDED: String = "needed"
    }
}
