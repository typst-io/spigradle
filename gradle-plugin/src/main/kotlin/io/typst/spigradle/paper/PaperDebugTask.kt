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

import io.typst.spigradle.client.ClientTask
import io.typst.spigradle.debug.DebugExtension
import io.typst.spigradle.debug.DebugPluginConfigurations
import io.typst.spigradle.debug.DebugTask
import io.typst.spigradle.debug.SingleRun
import io.typst.spigradle.paper.PaperDownloadTask
import io.typst.spigradle.paper.PluginDependencyPrepareTask
import io.typst.spigradle.paper.PaperPlugin.Companion.getMinecraftMinimumJavaVersion
import org.gradle.api.GradleException
import org.gradle.api.Project

internal object PaperDebugTask {
    internal fun register(project: Project, paperCtx: PaperDebugRegistrationContext) {
        val ctx = paperCtx.ctx
        val paperDebugExt = project.extensions.getByType(DebugExtension::class.java).apply {
            jvmArgs.convention(jvmDebugPort.map { port ->
                // only from this machine: whoever connects to it can run any code, without a password
                listOf("-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=127.0.0.1:${port}")
            })
            programArgs.convention(listOf("nogui"))
        }
        val downloadPaper = project.tasks.register("downloadPaper", PaperDownloadTask::class.java) {
            group = ctx.taskGroupName

            version.set(paperDebugExt.version)
            outputFile.set(ctx.getDownloadOutputFile(project))
            offline.set(project.gradle.startParameter.isOffline)
        }
        val debugPlugins = DebugPluginConfigurations.register(project, ctx)
        val preparePluginDependencies =
            project.tasks.register("preparePluginDependencies", PluginDependencyPrepareTask::class.java) {
                group = ctx.taskGroupName

                pluginNames.set(paperDebugExt.downloadSoftDepend.map { downloadSoftDepend ->
                    if (downloadSoftDepend) {
                        (paperCtx.depend.orNull ?: emptySet()) + (paperCtx.softDepend.orNull ?: emptySet())
                    } else paperCtx.depend.orNull ?: emptySet()
                })
                downloadSoftDepend.set(paperDebugExt.downloadSoftDepend)
                pluginName.set(paperCtx.pluginName)
                debugPluginFiles.from(debugPlugins.files)
                outputDir.set(ctx.getDebugArtifactDir(project))
                // don't capture the extension in doFirst, only what it needs
                val minecraftVersion = paperDebugExt.version
                val javaVersion = paperDebugExt.javaVersion.zip(minecraftVersion) { version, minecraft ->
                    // the server runs with javaHome, which may be newer if the user has set only that
                    version.asInt().takeIf { it >= getMinecraftMinimumJavaVersion(minecraft) }
                        ?: ClientTask.findJavaVersion(paperDebugExt) ?: version.asInt()
                }
                val extensionName = ctx.extensionName
                // the check in doFirst has to run again when either of them changes
                inputs.property("minecraftVersion", minecraftVersion)
                inputs.property("javaVersion", javaVersion).optional(true)

                project.pluginManager.withPlugin("java") {
                    val artifacts = project.configurations.named("compileClasspath").map {
                        it.incoming.artifactView { isLenient = true }.artifacts
                    }
                    localPluginFiles.from(
                        PluginDependencyPrepareTask.localJarFiles(artifacts.flatMap { it.resolvedArtifacts })
                    )
                }

                doFirst {
                    // NOTE: minJavaVer required consistent maintenance
                    // REFERENCE: https://docs.papermc.io/paper/getting-started/#requirements
                    val minimumJavaVersion = getMinecraftMinimumJavaVersion(minecraftVersion.get())
                    val actualJavaVersion = javaVersion.orNull
                    if (actualJavaVersion != null && actualJavaVersion < minimumJavaVersion) {
                        // https://docs.gradle.org/current/userguide/reporting_problems.html
                        throw GradleException("Paper ${minecraftVersion.get()} requires at least Java ${minimumJavaVersion}! Please set the `java.toolchain.languageVersion`, or `${extensionName}.javaVersion` to JavaLanguageVersion.of(${minimumJavaVersion}), or kotlin.jvmToolchain(${minimumJavaVersion}) if Kotlin!")
                    }
                }
            }
        DebugTask.register(
            project,
            ctx.copy(
                downloadTask = downloadPaper,
                extraTasks = listOf(preparePluginDependencies),
                debugPlugins = debugPlugins,
            )
        )
        // the client joins the server of its project
        SingleRun.register(project, listOf(ctx.runTaskName, ClientTask.RUN_TASK_NAME), debugPlugins.projects)
    }
}
