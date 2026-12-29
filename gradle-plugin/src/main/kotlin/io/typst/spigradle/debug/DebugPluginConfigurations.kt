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

import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import org.gradle.api.attributes.AttributeCompatibilityRule
import org.gradle.api.attributes.AttributeDisambiguationRule
import org.gradle.api.attributes.Category
import org.gradle.api.attributes.CompatibilityCheckDetails
import org.gradle.api.attributes.LibraryElements
import org.gradle.api.attributes.MultipleCandidatesDetails
import org.gradle.api.attributes.Usage
import org.gradle.api.file.FileCollection
import org.gradle.api.plugins.JavaPlugin
import org.gradle.api.provider.Provider

/**
 * The other plugins that are put into the debug server.
 *
 * @property files the jars of the plugins
 * @property projects the paths of the projects of the same build that the plugins are from
 * @property misplacedProjects the paths of the plugin projects in `runtimeOnly`, which aren't put into the server
 */
internal class DebugPlugins(
    val files: FileCollection,
    val projects: Provider<Set<String>>,
    val misplacedProjects: Provider<Set<String>>,
)

/**
 * The configurations that find the other plugins for the debug server:
 *
 * - The projects in `compileOnly` that are plugins too, and the ones that those need: the code uses them, so the server
 *   has to have them.
 * - What is declared in `run${PlatformName}Only`, which the code doesn't use.
 */
internal object DebugPluginConfigurations {
    /**
     * What a project gives to the debug servers of the others: [DebugExtension.jarFile], which may not be the output of
     * `jar`. It isn't `java-runtime`, or it would be ambiguous for who uses the project as a library.
     */
    private const val PLUGIN_USAGE = "spigradle-plugin"

    /**
     * [PLUGIN_USAGE], or the ordinary jar of what isn't built with Spigradle, e.g. a plugin of a repository.
     */
    private const val PLUGIN_OR_JAR_USAGE = "spigradle-plugin-or-jar"

    internal abstract class UsageCompatibilityRule : AttributeCompatibilityRule<Usage> {
        override fun execute(details: CompatibilityCheckDetails<Usage>) {
            if (details.consumerValue?.name == PLUGIN_OR_JAR_USAGE &&
                details.producerValue?.name in setOf(PLUGIN_USAGE, Usage.JAVA_RUNTIME)
            ) {
                details.compatible()
            }
        }
    }

    internal abstract class UsageDisambiguationRule : AttributeDisambiguationRule<Usage> {
        override fun execute(details: MultipleCandidatesDetails<Usage>) {
            if (details.consumerValue?.name == PLUGIN_OR_JAR_USAGE) {
                details.candidateValues.find { it.name == PLUGIN_USAGE }?.let { details.closestMatch(it) }
            }
        }
    }

    fun register(project: Project, ctx: DebugRegistrationContext): DebugPlugins {
        val configurations = project.configurations
        project.dependencies.attributesSchema.attribute(Usage.USAGE_ATTRIBUTE) {
            compatibilityRules.add(UsageCompatibilityRule::class.java)
            disambiguationRules.add(UsageDisambiguationRule::class.java)
        }
        val runOnly = configurations.create(ctx.runOnlyConfigurationName) {
            isCanBeConsumed = false
            isCanBeResolved = true
            // the libraries of a plugin aren't plugins
            isTransitive = false
            description = "Other plugins to put into the debug server, which aren't in the jar of this one."
            setAttributes(project, this, PLUGIN_OR_JAR_USAGE)
        }
        val files = project.files(runOnly)
        val projects = project.objects.setProperty(String::class.java)
        val misplacedProjects = project.objects.setProperty(String::class.java)
        project.pluginManager.withPlugin("java") {
            val compileOnly = configurations.named(JavaPlugin.COMPILE_ONLY_CONFIGURATION_NAME)
            configurations.create("${ctx.runTaskName}Elements") {
                isCanBeConsumed = true
                isCanBeResolved = false
                description = "The plugin jar for the debug servers of other projects."
                // who puts this plugin into a server needs these too
                extendsFrom(compileOnly.get())
                setAttributes(project, this, PLUGIN_USAGE)
                outgoing.artifact(ctx.jarFile)
            }
            val plugins = createPluginProjects(project, "${ctx.runTaskName}Plugins", compileOnly.get(), runOnly)
            files.from(
                plugins.incoming.artifactView {
                    // most of them aren't plugins
                    lenient(true)
                    componentFilter { it is ProjectComponentIdentifier }
                }.files.filter { findPluginName(it) != null } // e.g. a library that only uses the extensions
            )
            projects.set(plugins.incoming.resolutionResult.rootComponent.map { root ->
                val paths = linkedSetOf<String>()
                fun visit(component: ResolvedComponentResult) {
                    findProjects(component).forEach { if (paths.add(it.path)) visit(it.component) }
                }
                visit(root)
                paths
            })
            val misplaced = createPluginProjects(
                project,
                "${ctx.runTaskName}Misplaced",
                configurations.getByName(JavaPlugin.RUNTIME_ONLY_CONFIGURATION_NAME)
            )
            misplacedProjects.set(misplaced.incoming.resolutionResult.rootComponent.map { root ->
                findProjects(root).mapTo(linkedSetOf()) { it.path }
            })
        }
        return DebugPlugins(files, projects, misplacedProjects)
    }

    private class ResolvedProject(val path: String, val component: ResolvedComponentResult)

    private fun findProjects(component: ResolvedComponentResult): List<ResolvedProject> =
        component.dependencies.filterIsInstance<ResolvedDependencyResult>().mapNotNull { dependency ->
            (dependency.selected.id as? ProjectComponentIdentifier)?.let { ResolvedProject(it.buildTreePath, dependency.selected) }
        }

    /**
     * Finds the projects in [sources] that are plugins. The others have nothing of [PLUGIN_USAGE], so they aren't resolved.
     */
    private fun createPluginProjects(project: Project, name: String, vararg sources: Configuration): Configuration =
        project.configurations.create(name) {
            isCanBeConsumed = false
            isCanBeResolved = true
            description = "The projects in ${sources.joinToString { it.name }} that are plugins."
            extendsFrom(*sources)
            setAttributes(project, this, PLUGIN_USAGE)
        }

    private fun setAttributes(project: Project, configuration: Configuration, usage: String) {
        val objects = project.objects
        configuration.attributes {
            attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage::class.java, usage))
            attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category::class.java, Category.LIBRARY))
            attribute(
                LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE,
                objects.named(LibraryElements::class.java, LibraryElements.JAR)
            )
        }
    }
}
