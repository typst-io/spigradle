/*
 * Copyright (c) 2025 Spigradle contributors.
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

import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.plugins.catalog.CatalogPluginExtension
import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.maven.tasks.PublishToMavenRepository

// used from `*-catalog` modules
class SpigradleCatalogPublishPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val spigradleCatalog = project.extensions.create("spigradleCatalog", SpigradleCatalogExtension::class.java)
        project.pluginManager.apply("version-catalog")
        project.pluginManager.apply("maven-publish")
        val ext = project.extensions.getByName("catalog") as CatalogPluginExtension
        // the plugin tests resolve the catalogs from here instead of polluting ~/.m2
        project.extensions.configure(PublishingExtension::class.java) {
            repositories.maven {
                name = "spigradleTest"
                url = project.isolated.rootProject.projectDirectory.dir("build/spigradle-test-repo").asFile.toURI()
            }
        }

        registerVersionTasks(project)

        // configure after the user's configuration, because there's no lazy property in versionCatalog
        project.afterEvaluate {
            // validate distinct
            val pluginMap = mutableMapOf<String, PluginDependency>()
            val libraryMap = mutableMapOf<String, Dependency>()
            val versionMap = mutableMapOf<String, Version>()
            for (ver in spigradleCatalog.versions.get()) {
                val theVersion = versionMap[ver.label]
                if (theVersion == null) {
                    versionMap[ver.label] = ver
                } else {
                    throw GradleException("Duplicated the version label '${ver.label}' between '${theVersion.version}' and '${ver.version}'!")
                }
            }
            for (dep in spigradleCatalog.plugins.get()) {
                val thePlugin = pluginMap[dep.label]
                if (thePlugin == null) {
                    pluginMap[dep.label] = dep
                } else {
                    throw GradleException("Duplicated the plugin label '${dep.label}' between '${thePlugin.id}' and '${dep.id}'!")
                }
            }
            for (dep in spigradleCatalog.libraries.get()) {
                val theLibrary = libraryMap[dep.label]
                if (theLibrary == null) {
                    libraryMap[dep.label] = dep
                } else {
                    throw GradleException("Duplicated the library label '${dep.label}' between '${theLibrary.toGA()}' and '${dep.toGA()}'!")
                }
            }

            // configure
            ext.versionCatalog {
                for ((version, label) in spigradleCatalog.versions.get()) {
                    version(label, version)
                }
                for (dep in spigradleCatalog.libraries.get()) {
                    library(dep.label, dep.group, dep.artifact).versionRef(dep.version.label)
                }
                for (dep in spigradleCatalog.plugins.get()) {
                    plugin(dep.label, dep.id).versionRef(dep.version.label)
                }
            }
        }
    }

    /**
     * The version of a catalog has to be raised whenever its content changes, e.g. with each release of Spigradle, and only
     * then. A published version can't be replaced, so it's checked before each publication.
     */
    private fun registerVersionTasks(project: Project) {
        val lock = project.gradle.sharedServices.registerIfAbsent("gradlePropertiesLock", GradlePropertiesLock::class.java) {
            maxParallelUsages.set(1)
        }
        project.tasks.withType(CatalogVersionTask::class.java).configureEach {
            dependsOn("generateCatalogAsToml")
            catalogFile.set(project.layout.buildDirectory.file("version-catalog/libs.versions.toml"))
            groupId.set(project.provider { project.group.toString() })
            artifactId.set(project.name)
            propertyName.set("catalog.${project.name.removeSuffix("-catalog")}.version")
            // they can be replaced to test the tasks
            repository.set(project.providers.gradleProperty("catalog.repository").orElse("https://repo1.maven.org/maven2"))
        }
        project.tasks.register("updateCatalogVersion", UpdateCatalogVersionTask::class.java) {
            propertiesFile.set(project.isolated.rootProject.projectDirectory.file("gradle.properties"))
            usesService(lock)
        }
        val check = project.tasks.register("checkCatalogVersion", CheckCatalogVersionTask::class.java) {
            catalogVersion.set(project.provider { project.version.toString() })
            pluginRepository.set(
                project.providers.gradleProperty("plugin.repository").orElse("https://plugins.gradle.org/m2")
            )
            resultFile.set(project.layout.buildDirectory.file("version-catalog/publication.txt"))
        }
        val publications = project.tasks.withType(PublishToMavenRepository::class.java)
            .matching { !it.name.endsWith("ToSpigradleTestRepository") }
        publications.configureEach {
            dependsOn(check)
            val resultFile = check.flatMap { it.resultFile }
            onlyIf("the catalog has changed since the published version") {
                resultFile.get().asFile.readText() == CheckCatalogVersionTask.NEEDED
            }
        }
        project.tasks.register("publishCatalog") {
            group = "publishing"
            description = "Publishes the catalog unless the same content is published already"
            dependsOn(publications)
        }
    }
}
