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

import org.gradle.api.Project
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider
import javax.inject.Inject

/**
 * What the plugins of all the platforms have in common: the defaults of the `paper`, `bungee` and `nukkit` extensions.
 *
 * It only has what every platform has. The main class isn't here, since each platform needs its own.
 *
 * ```kotlin
 * spigradle {
 *     name = "MyPlugin"
 *     authors = listOf("Me")
 *     depend = listOf("LuckPerms")
 * }
 * paper {
 *     depend = listOf("LuckPerms", "Vault") // replaces the shared one
 * }
 * ```
 *
 * What isn't set is taken from the `spigradle` extension of the closest parent project that has one, so the root project
 * can share it with a module for each platform.
 *
 * @property name Defaults to `project.name` in pascal case, e.g. `my-plugin` to `MyPlugin`
 * @property version Defaults to `project.version`
 * @property description Defaults to `project.description`
 * @property authors The names of the authors, which are joined with a comma for BungeeCord, since it has only one `author`
 * @property depend The names of the plugins that are required
 * @property softDepend The names of the plugins that are optional
 */
abstract class SpigradleExtension @Inject constructor(private val project: Project) {
    abstract val name: Property<String>
    abstract val version: Property<String>
    abstract val description: Property<String>
    abstract val authors: ListProperty<String>
    abstract val depend: ListProperty<String>
    abstract val softDepend: ListProperty<String>

    // The defaults of the project aren't conventions of the properties, or the modules would inherit those of their parent
    internal val nameOrDefault: Provider<String>
        get() = name.orElse(project.provider { project.name.asCamelCase(true) })
    internal val versionOrDefault: Provider<String>
        get() = version.orElse(project.provider { project.version.toString() })
    internal val descriptionOrDefault: Provider<String>
        get() = description.orElse(project.provider { project.description })

    internal fun inherit(parent: SpigradleExtension) {
        name.convention(parent.name)
        version.convention(parent.version)
        description.convention(parent.description)
        authors.convention(parent.authors)
        depend.convention(parent.depend)
        softDepend.convention(parent.softDepend)
    }
}
