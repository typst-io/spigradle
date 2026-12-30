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

package io.typst.spigradle

import org.gradle.api.Plugin
import org.gradle.api.Project

/**
 * The base plugin of all the platforms, which provides:
 *
 * Extensions (configuration blocks, NOT tasks):
 * - spigradle([SpigradleExtension]): what the plugins of all the platforms have in common
 *
 * The plugins of the platforms apply it. Apply it to the root project to share the extension with the modules.
 */
class SpigradleBasePlugin : Plugin<Project> {
    companion object {
        @JvmStatic
        val EXTENSION_NAME: String = "spigradle"
    }

    override fun apply(project: Project) {
        val extension = project.extensions.create(EXTENSION_NAME, SpigradleExtension::class.java)
        generateSequence(project.parent) { it.parent }
            .firstNotNullOfOrNull { it.extensions.findByType(SpigradleExtension::class.java) }
            ?.let { extension.inherit(it) }
    }
}
