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

package io.typst.spigradle.paper

import io.typst.spigradle.*
import io.typst.spigradle.client.ClientExtension
import io.typst.spigradle.client.ClientTask
import io.typst.spigradle.debug.DebugExtension
import io.typst.spigradle.debug.DebugRegistrationContext
import io.typst.spigradle.paper.PaperBasePlugin.Companion.PLATFORM_NAME
import io.typst.spigradle.scenario.ScenarioSetupTask
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.attributes.Usage
import org.gradle.api.plugins.JavaBasePlugin
import org.gradle.api.plugins.JavaPlugin
import org.gradle.api.tasks.TaskProvider
import org.gradle.api.tasks.bundling.Jar

/**
 * The Paper plugin that provides:
 *
 * Applies plugins:
 * - java-base([JavaBasePlugin])
 * - io.typst.spigradle.paper-base([PaperBasePlugin])
 *
 * Optional plugins:
 * - java: You must manually apply it if you develop a pure java project.
 * - org.jetbrains.gradle.plugin.idea-ext (recommended for IntelliJ IDEA) **Important:** Only applies on the root project
 *
 * Dependency configurations:
 * - paperLibrary: Compile only dependencies that will be exported to plugin.yml libraries.
 * - paperLibrariesClasspath: Resolvable view of paperLibrary for generating plugin.yml libraries.
 * - runPaperOnly: Other plugins to put into the debug server, e.g. `runPaperOnly(project(":admin"))`. The projects in `compileOnly` that apply this plugin are put into it without this.
 * - runPaperElements: The plugin jar([DebugExtension.jarFile]) for the debug servers of other projects.
 *
 * Tasks:
 * - generatePaperPluginDescriptor([io.typst.spigradle.YamlGenerate]): task to generate `plugin.yml`.
 * - generatePaperPluginYaml([io.typst.spigradle.YamlGenerate]): task to generate `paper-plugin.yml`, only if an option that only it has is set, see [PaperExtension].
 * - detectPaperEntrypoints([io.typst.spigradle.SubclassDetection]): task to detect the main class.
 *
 * Tasks for debugging:
 * - runPaper([Task][org.gradle.api.Task]): task to start the server in a new terminal window with the server platform (Paper). The debug directory is `$PROJECT_HOME/.gradle/spigradle-debug/${platform}`
 *   - dependsOn: `preparePaper`
 *   - If several projects have it, `./gradlew runPaper` only starts the server that has the plugins of all of them. So does `runClient`
 * - cleanPaper([Delete][org.gradle.api.tasks.Delete]): task to delete the whole debug server of the project, including its worlds
 * - cleanCachePaper([Delete][org.gradle.api.tasks.Delete]): task to clean the global cached `paper.jar` file
 *
 * Tasks for the client, configured by `paperRun.client`([ClientExtension]):
 * - runClient([io.typst.spigradle.client.ClientRunTask]): task to run only the Minecraft client. The game directory is `$PROJECT_HOME/.gradle/spigradle-debug/client`
 *   - dependsOn: `downloadClient`
 * - downloadClient([io.typst.spigradle.client.ClientDownloadTask]): task to download the client and the mods it needs. The download path is `$GRADLE_USER_HOME/spigradle-debug-jars/client`
 * - cleanCacheClient([Delete][org.gradle.api.tasks.Delete]): task to clean the global cached clients
 *
 * Tasks for scenarios:
 * - setupScenario([ScenarioSetupTask]): task to let an AI tool test the plugin on the debug server with the client. It installs the SDK, and the skill for the AI tools, e.g. in `.claude/skills` of the root project
 *
 * Trivial tasks for debugging:
 * - preparePluginDependencies([PluginDependencyPrepareTask]): task to download the plugin dependencies
 * - copyArtifactJar([org.gradle.api.tasks.Copy]): task to copy the project artifact JAR and those of the other plugins, writes `eula.txt`.
 * - downloadPaper([PaperDownloadTask]): task to download the latest build of the version. The download path is `$GRADLE_USER_HOME/spigradle-debug-jars/${platform}/$version/${platform}.jar`
 * - createJavaDebugScript([io.typst.spigradle.debug.CreateJavaDebugScriptTask]): writes a script file to run the server on Windows/Unix
 * - preparePaper([org.gradle.api.Task]): A lifecycle task to prepare debugs
 *   - dependsOn: `downloadPaper`, `copyArtifactJar`, `createJavaDebugScript`, `preparePluginDependencies`
 *
 * IDEA run configurations (NOTE: These are only generated if the plugin `org.jetbrains.gradle.plugin.idea-ext` applied):
 * - Debug$ProjectName: `Remote JVM Debug` configuration
 *     - port: [DebugExtension.jvmDebugPort]
 * - Run$ProjectName: `JAR Application` configuration that you can run or debug from the Run/Debug button UI
 *     - beforeRun: Gradle task `preparePaper`
 *     - NOTE: You need to click the Refresh Gradle Project button in IDEA if you change the paperRun extension.
 */
class PaperPlugin : Plugin<Project> {
    companion object {
        internal val spec: PlatformPluginSpec = PlatformPluginSpec(
            PLATFORM_NAME,
            "plugin.yml",
            listOf(
                PluginDescriptorProperty("main", "org/bukkit/plugin/java/JavaPlugin", mandatory = true)
            )
        )

        /**
         * `paper-plugin.yml`, which is generated in addition to the one of [spec].
         */
        internal val paperPluginSpec: PlatformPluginSpec = PlatformPluginSpec(
            PLATFORM_NAME,
            "paper-plugin.yml",
            listOf(
                PluginDescriptorProperty("main", "org/bukkit/plugin/java/JavaPlugin", mandatory = true),
                PluginDescriptorProperty("bootstrapper", "io/papermc/paper/plugin/bootstrap/PluginBootstrap"),
                PluginDescriptorProperty("loader", "io/papermc/paper/plugin/loader/PluginLoader"),
                PluginDescriptorProperty("api-version", mandatory = true),
            )
        )

        @JvmStatic
        val GENERATE_PLUGIN_DESCRIPTOR_TASK_NAME: String = spec.generateDescriptorTaskName

        @JvmStatic
        val GENERATE_PAPER_PLUGIN_YAML_TASK_NAME: String = "generatePaperPluginYaml"

        @JvmStatic
        val DETECT_ENTRYPOINTS_TASK_NAME: String = spec.detectEntrypointsTaskName

        @JvmStatic
        val PAPER_LIBRARY_CONFIGURATION_NAME: String = "paperLibrary"

        @JvmStatic
        val PAPER_LIBRARIES_CLASSPATH_CONFIGURATION_NAME: String = "paperLibrariesClasspath"

        /**
         * @return the lowest version of Java that Minecraft [semVer] runs with, or 0 if [semVer] isn't a known form
         */
        internal fun getMinecraftMinimumJavaVersion(semVer: String): Int {
            // drop the pre-release suffix, e.g. 1.21.4-pre1, 26.4-rc-2
            val versions = semVer.substringBefore("-").split(".").map { it.toIntOrNull() ?: return 0 }
            val major = versions[0]
            val minor = versions.getOrNull(1) ?: return 0
            val fix = versions.getOrNull(2) ?: 0
            // NOTE: required consistent maintenance
            return if (major == 1) {
                if (minor <= 16) {
                    // https://www.minecraftforum.net/forums/minecraft-java-edition/discussion/3041524-help-will-this-laptop-play-java
                    8
                } else if (minor <= 17) {
                    // https://www.minecraft.net/en-us/article/minecraft-snapshot-21w19a
                    16
                } else if (minor < 20 || (minor == 20 && fix <= 4)) {
                    // https://www.minecraft.net/en-us/article/minecraft-1-18-pre-release-2
                    17
                } else {
                    // https://www.minecraft.net/en-us/article/minecraft-snapshot-24w14a
                    21
                }
            } else {
                25
            }
        }

        internal fun createModuleRegistrationContext(project: Project): ModuleRegistrationContext {
            val extension = project.extensions.getByType(PaperExtension::class.java)
            return spec.createModuleRegistrationContext(project, project.provider { extension.toMap() })
        }

        internal fun createPaperDebugRegistrationContext(
            project: Project,
        ): PaperDebugRegistrationContext {
            val extension = project.extensions.getByType(PaperExtension::class.java)
            val debugExtension = project.extensions.getByType(DebugExtension::class.java)
            val jarFile = project.propertyPlugin("java").flatMap {
                debugExtension.jarFile.convention(
                    project.tasks.named("jar", Jar::class.java).flatMap { it.archiveFile }
                )
            }
            return PaperDebugRegistrationContext(
                DebugRegistrationContext(
                    PLATFORM_NAME,
                    debugExtension.version,
                    "",
                    "plugins",
                    jarFile,
                    debugExtension.jvmArgs,
                    debugExtension.programArgs,
                    debugExtension.jvmDebugPort,
                    debugExtension.javaHome.map { it.file("bin/java") },
                    false,
                    debugExtension.eula,
                ),
                depend = project.provider { extension.findRequiredPlugins() },
                softDepend = project.provider { extension.findOptionalPlugins() },
                pluginName = extension.name,
            )
        }

        /**
         * Paper reads only `paper-plugin.yml` from a jar that has both files, so it's only generated for who needs it.
         */
        private fun registerPaperPluginYamlTask(
            project: Project,
            extension: PaperExtension,
            detectionTask: TaskProvider<SubclassDetection>,
        ) {
            val isEnabled = project.provider { extension.hasPaperPluginOptions() }
            val ctx = paperPluginSpec.createModuleRegistrationContext(
                project, project.provider { extension.toPaperPluginMap() }, mapOf(
                    "bootstrapper" to extension.enableBootstrapper,
                    "loader" to extension.enableLoader,
                )
            ).copy(generateDescriptorTaskName = GENERATE_PAPER_PLUGIN_YAML_TASK_NAME)
            detectionTask.configure {
                // it has the main class too, which both files need
                outputFileBySuperclass.set(ctx.getOutputFileBySuperclass())
            }
            val ignoredOptions = project.provider { extension.findOptionsIgnoredByPaperPlugin() }
            registerYamlGenerateTask(project, ctx, detectionTask, isEnabled, "paper-plugin").configure {
                description = "Generates paper-plugin.yml if an option that only it has is set"
                doFirst {
                    val ignored = ignoredOptions.get()
                    if (ignored.isNotEmpty()) {
                        logger.warn(
                            "[Spigradle] Paper will ignore ${ignored.joinToString(" and ")} of the paper extension: it reads only " +
                                    "paper-plugin.yml, which has no such options, if the jar has one. It's generated because " +
                                    "of an option that only it has, e.g. bootstrapper. " +
                                    "See https://docs.papermc.io/paper/dev/getting-started/paper-plugins/"
                        )
                    }
                }
            }
        }
    }

    override fun apply(project: Project) {
        // apply base plugins
        project.pluginManager.apply(JavaBasePlugin::class.java)
        project.pluginManager.apply(PaperBasePlugin::class.java)

        // configure extension
        val extension = project.extensions.getByType(PaperExtension::class.java)

        project.pluginManager.withPlugin("java") {
            // register configuration: https://docs.gradle.org/current/userguide/declaring_configurations.html#sec:defining-custom-configurations
            val paperLibrary = project.configurations.create(PAPER_LIBRARY_CONFIGURATION_NAME).apply {
                isCanBeConsumed = false
                isCanBeResolved = false
                description = "Compile only dependencies that will be exported to plugin.yml libraries."
            }
            project.configurations.named(JavaPlugin.COMPILE_ONLY_CONFIGURATION_NAME).configure {
                extendsFrom(paperLibrary)
            }
            val paperLibrariesClasspath =
                project.configurations.create(PAPER_LIBRARIES_CLASSPATH_CONFIGURATION_NAME).apply {
                    isCanBeConsumed = false
                    isCanBeResolved = true
                    isTransitive = false
                    extendsFrom(paperLibrary)
                    description =
                        "Resolvable view of ${PAPER_LIBRARY_CONFIGURATION_NAME} for generating plugin.yml libraries."

                    attributes {
                        attribute(Usage.USAGE_ATTRIBUTE, project.objects.named(Usage::class.java, Usage.JAVA_API))
                    }
                }
            val pluginLibsProp = project.provider {
                paperLibrariesClasspath.toGAVStrings()
            }
            extension.libraries.convention(pluginLibsProp)
        }

        // configure tasks
        val ctx = spec.createModuleRegistrationContext(project, project.provider { extension.toMap() })
        val (detectionTask) = registerDescriptorGenTask(project, ctx)
        registerPaperPluginYamlTask(project, extension, detectionTask)
        val debugCtx = createPaperDebugRegistrationContext(project)
        PaperDebugTask.register(project, debugCtx)
        val clientExtension = ClientTask.createExtension(project, project.extensions.getByType(DebugExtension::class.java))
        ClientTask.register(project, debugCtx.ctx, clientExtension)
        ScenarioSetupTask.register(project, debugCtx.ctx)
    }
}
