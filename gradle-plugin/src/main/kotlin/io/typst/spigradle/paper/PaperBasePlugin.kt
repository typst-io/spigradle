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

import io.typst.spigradle.debug.DebugExtension
import io.typst.spigradle.SpigradleBasePlugin
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.plugins.ExtensionAware
import org.gradle.kotlin.dsl.create

/**
 * The Paper base plugin that provides:
 *
 * Applies plugins:
 * - io.typst.spigradle.base([SpigradleBasePlugin]): the `spigradle` extension, which has the defaults for this platform
 *
 * Extensions (configuration blocks, NOT tasks):
 * - paper([PaperExtension]): extension for `plugin.yml` and `paper-plugin.yml`
 * - repositories#paperRepos([PaperRepositoryExtension]): extension for Paper repository DSL.
 * - paperRun([DebugExtension]): extension for Paper debugging (configures `runPaper` task)
 *     - jvmArgs: defaults to `-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=127.0.0.1:${jvmDebugPort}`
 *     - programArgs: defaults to `nogui`
 */
class PaperBasePlugin : Plugin<Project> {
    companion object {
        @JvmStatic
        val PLATFORM_NAME: String = "paper"
    }

    override fun apply(project: Project) {
        project.pluginManager.apply(SpigradleBasePlugin::class.java)
        // register repo extension
        (project.repositories as ExtensionAware).extensions.create(
            "paperRepos",
            PaperRepositoryExtension::class,
            project
        )
        // register paper extension
        project.extensions.create(PLATFORM_NAME, PaperExtension::class)
        // register paper debug extension
        project.extensions.create("paperRun", DebugExtension::class.java).apply {
            jvmArgs.convention(jvmDebugPort.map { port ->
                // only from this machine: whoever connects to it can run any code, without a password
                listOf("-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=127.0.0.1:${port}")
            })
            programArgs.convention(listOf("nogui"))
        }
    }
}
