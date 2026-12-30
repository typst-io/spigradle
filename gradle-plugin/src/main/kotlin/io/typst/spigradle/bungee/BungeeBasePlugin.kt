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

package io.typst.spigradle.bungee

import io.typst.spigradle.SpigradleBasePlugin
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.plugins.ExtensionAware
import org.gradle.kotlin.dsl.create

/**
 * The BungeeCord base plugin that provides:
 *
 * Applies plugins:
 * - io.typst.spigradle.base([SpigradleBasePlugin]): the `spigradle` extension, which has the defaults for this platform
 *
 * Extensions (configuration blocks, NOT tasks):
 * - bungee([BungeeExtension]): extension for the BungeeCord environment
 * - repositories#bungeeRepos([BungeeRepositoryExtension]): extension for BungeeCord repository DSL.
 */
class BungeeBasePlugin : Plugin<Project> {
    companion object {
        @JvmStatic
        val PLATFORM_NAME: String = "bungee"
    }

    override fun apply(project: Project) {
        project.pluginManager.apply(SpigradleBasePlugin::class.java)
        // register bungee ext
        project.extensions.create(PLATFORM_NAME, BungeeExtension::class)
        // register repo ext
        (project.repositories as ExtensionAware).extensions.create(
            "bungeeRepos",
            BungeeRepositoryExtension::class,
            project
        )
    }
}