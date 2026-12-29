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

import io.typst.spigradle.Command
import io.typst.spigradle.Permission
import io.typst.spigradle.SpigradleExtension
import org.gradle.api.NamedDomainObjectContainer
import org.gradle.api.Project
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import javax.inject.Inject

/**
 * Paper configuration for the `plugin.yml` descriptor, and for `paper-plugin.yml` if any of its options is set.
 *
 * `plugin.yml` is always generated. `paper-plugin.yml` is generated too as soon as one of the options that only it has is
 * set: [bootstrapper], [loader], [bootstrapDependencies], [serverDependencies], [enableBootstrapper] or [enableLoader].
 *
 * **Important:** Paper reads only `paper-plugin.yml` from a jar that has both, so [commands] and [libraries] have no effect
 * on Paper then, and `JavaPlugin#getCommand` throws in `onEnable`. The rest is written into both files. See:
 * [Paper plugins](https://docs.papermc.io/paper/dev/getting-started/paper-plugins/)
 *
 * Groovy example:
 * ```groovy
 * paper {
 *   authors = ['Me', 'Someone']
 *   depend = ['ProtocolLib', 'Vault']
 *   softDepend = ['MySoftLib']
 *   apiVersion = '1.15'
 *   load = 'STARTUP'
 *   commands {
 *     register('give') {
 *       aliases = ['giv', 'i']
 *       description = 'Give command.'
 *       permission = 'test.foo'
 *       permissionMessage = 'You do not have permission!'
 *       usage = '/<command> [item] [amount]'
 *     }
 *   }
 *   permissions {
 *     register('test.foo') {
 *       description = 'Allows the foo command'
 *       defaults = 'true'
 *     }
 *     register('test.*') {
 *       description = 'Wildcard permission'
 *       defaults = 'op'
 *       children = ['test.foo': true]
 *     }
 *   }
 * }
 * ```
 *
 * Kotlin example:
 * ```kotlin
 * paper {
 *   authors = listOf("Me")
 *   depend = listOf("ProtocolLib", "Vault")
 *   softDepend = listOf("MySoftLib")
 *   apiVersion = "1.15"
 *   load = "STARTUP"
 *   commands {
 *     register("give") {
 *       aliases = listOf("giv", "i")
 *       description = "Give command."
 *       permission = "test.foo"
 *       permissionMessage = "You do not have permission!"
 *       usage = "/<command> [item] [amount]"
 *     }
 *   }
 *   permissions {
 *     register("test.foo") {
 *       description = "Allows the foo command"
 *       defaults = "true"
 *     }
 *     register("test.*") {
 *       description = "Wildcard permission"
 *       defaults = "op"
 *       children = mapOf("test.foo" to true)
 *     }
 *   }
 * }
 * ```
 *
 * An example with `paper-plugin.yml`:
 * ```kotlin
 * paper {
 *   apiVersion = "1.21"
 *   depend = listOf("Vault")
 *   bootstrapper = "com.example.MyBootstrap"
 * }
 * ```
 *
 * See also: https://docs.papermc.io/paper/dev/plugin-yml/
 *
 * @property main Defaults to main class detected by the `detectPaperEntrypoints` task ([io.typst.spigradle.SubclassDetection])
 * @property name Defaults to `project.name.caseKebabToPascal()`
 * @property version Defaults to `project.version`
 * @property description Defaults to `project.description`
 */
abstract class PaperExtension @Inject constructor(private val project: Project) {

    /**
     * The name of main class that extends [org.bukkit.plugin.java.JavaPlugin].
     *
     * Defaults to the class that auto-detected by [io.typst.spigradle.SubclassDetection]
     *
     * See: [plugin.yml Reference](https://docs.papermc.io/paper/dev/plugin-yml/)
     */
    abstract val main: Property<String>

    /**
     * The name of your plugin.
     *
     * Defaults to [Project.getName].
     *
     * See: [plugin.yml Reference](https://docs.papermc.io/paper/dev/plugin-yml/)
     */
    abstract val name: Property<String>

    /**
     * The version of your plugin.
     *
     * Defaults to [Project.getVersion]
     *
     * See: [plugin.yml Reference](https://docs.papermc.io/paper/dev/plugin-yml/)
     */
    abstract val version: Property<String>

    abstract val description: Property<String>

    abstract val website: Property<String>
    abstract val authors: ListProperty<String>
    abstract val apiVersion: Property<String>

    /**
     * The load order of your plugin.
     *
     * Available values:
     * - POSTWORLD(default)
     * - STARTUP
     *
     * See: [plugin.yml Reference](https://docs.papermc.io/paper/dev/plugin-yml/)
     */
    abstract val load: Property<String>
    abstract val prefix: Property<String>
    abstract val depend: ListProperty<String>
    abstract val softDepend: ListProperty<String>
    abstract val loadBefore: ListProperty<String>

    /**
     * Runtime libraries of your plugin that will be loaded without shading(fat-jar) by Minecraft 1.17 or higher.
     *
     * Example: `com.squareup.okhttp3:okhttp:4.9.0`
     *
     * Paper doesn't load them if `paper-plugin.yml` is generated too, use a [loader] then.
     *
     * See also: [Spigot & BungeeCord 1.17](https://www.spigotmc.org/threads/spigot-bungeecord-1-17.510208/#post-4184317)
     */
    abstract val libraries: ListProperty<String>

    /**
     * DSL container for the [commands] configuration.
     *
     * Paper doesn't register them if `paper-plugin.yml` is generated too, use the
     * [Brigadier API](https://docs.papermc.io/paper/dev/command-api/basics/introduction/) then.
     *
     * Groovy Example:
     * ```groovy
     * commands {
     *   give {
     *     aliases 'giv', 'i'
     *     description 'Give command.'
     *   }
     * }
     * ```
     *
     * Kotlin Example:
     *
     * ```kotlin
     * commands {
     *   register("give") {
     *     aliases = listOf("giv", "i")
     *     description = "Give command."
     *   }
     * }
     * ```
     *
     * See: [plugin.yml Reference](https://docs.papermc.io/paper/dev/plugin-yml/)
     */
    abstract val commands: NamedDomainObjectContainer<Command>

    /**
     * DSL container for the [permissions] configuration.
     *
     * Groovy Example:
     * ```groovy
     * permissions {
     *   'test.foo' {
     *     description 'Allows foo command.'
     *     defaults 'true'
     *   }
     * }
     * ```
     *
     * Kotiln Example:
     * ```kotlin
     * permissions {
     *   register("test.foo") {
     *     description = "Allows foo command."
     *     defaults = "true"
     *   }
     * }
     * ```
     *
     * See: [plugin.yml Reference](https://docs.papermc.io/paper/dev/plugin-yml/)
     */
    abstract val permissions: NamedDomainObjectContainer<Permission>

    /**
     * The name of the class that implements `PluginBootstrap`, which runs before the server starts.
     *
     * An option of `paper-plugin.yml`, which is generated too if this is set.
     */
    abstract val bootstrapper: Property<String>

    /**
     * The name of the class that implements `PluginLoader`, which builds the classpath of the plugin.
     *
     * An option of `paper-plugin.yml`, which is generated too if this is set.
     */
    abstract val loader: Property<String>

    /**
     * Whether to detect [bootstrapper], like [main].
     *
     * An option of `paper-plugin.yml`, which is generated too if this is `true`.
     */
    abstract val enableBootstrapper: Property<Boolean>

    /**
     * Whether to detect [loader], like [main].
     *
     * An option of `paper-plugin.yml`, which is generated too if this is `true`.
     */
    abstract val enableLoader: Property<Boolean>

    /**
     * The plugins that the [bootstrapper] needs.
     *
     * An option of `paper-plugin.yml`, which is generated too if there is any.
     */
    abstract val bootstrapDependencies: NamedDomainObjectContainer<PaperPluginDependency>

    /**
     * The plugins that the plugin needs, with what [depend], [softDepend] and [loadBefore] can't tell. Those are written into
     * `paper-plugin.yml` too, so only declare here what differs from them.
     *
     * An option of `paper-plugin.yml`, which is generated too if there is any.
     *
     * ```kotlin
     * paper {
     *   depend = listOf("Vault")
     *   serverDependencies {
     *     register("Vault") { joinClasspath = false }
     *   }
     * }
     * ```
     */
    abstract val serverDependencies: NamedDomainObjectContainer<PaperPluginDependency>

    init {
        val shared = project.extensions.getByType(SpigradleExtension::class.java)
        name.convention(shared.nameOrDefault)
        version.convention(shared.versionOrDefault)
        description.convention(shared.descriptionOrDefault)
        authors.convention(shared.authors)
        depend.convention(shared.depend)
        softDepend.convention(shared.softDepend)
    }

    val POSTWORLD: String = "POSTWORLD"
    val STARTUP: String = "STARTUP"

    fun toMap(): Map<String, Any?> {
        return mapOf(
            "main" to main.orNull, // to retain order (file fallback property)
            "name" to name.orNull,
            "version" to version.orNull,
            "description" to description.orNull,
            "website" to website.orNull,
            "authors" to authors.orNull?.ifEmpty { null },
            "api-version" to apiVersion.orNull,
            "load" to load.orNull,
            "prefix" to prefix.orNull,
            "depend" to depend.orNull?.ifEmpty { null },
            "softdepend" to softDepend.orNull?.ifEmpty { null },
            "loadbefore" to loadBefore.orNull?.ifEmpty { null },
            "libraries" to libraries.orNull?.ifEmpty { null },
            "commands" to commands.toList().associate {
                it.name to it.toMap()
            }.ifEmpty { null },
            "permissions" to permissions.toList().associate {
                it.name to it.toMap()
            }.ifEmpty { null },
        )
    }

    /**
     * Whether any option that only `paper-plugin.yml` has is set.
     */
    internal fun hasPaperPluginOptions(): Boolean =
        bootstrapper.isPresent || loader.isPresent
                || enableBootstrapper.getOrElse(false) || enableLoader.getOrElse(false)
                || bootstrapDependencies.isNotEmpty() || serverDependencies.isNotEmpty()

    /**
     * What is set for `plugin.yml`, but has no equivalent in `paper-plugin.yml`.
     */
    internal fun findOptionsIgnoredByPaperPlugin(): List<String> = listOfNotNull(
        "commands".takeIf { commands.isNotEmpty() },
        "libraries".takeIf { !libraries.orNull.isNullOrEmpty() },
    )

    /**
     * The content of `paper-plugin.yml`.
     */
    internal fun toPaperPluginMap(): Map<String, Any?> {
        val dependencies = mapOf(
            "bootstrap" to bootstrapDependencies.toList().associate { it.name to it.toMap() }.ifEmpty { null },
            "server" to createServerDependencies().ifEmpty { null },
        ).filterValues { it != null }
        return toMap() - setOf("depend", "softdepend", "loadbefore", "libraries", "commands") + mapOf(
            "bootstrapper" to bootstrapper.orNull,
            "loader" to loader.orNull,
            "dependencies" to dependencies.ifEmpty { null },
        )
    }

    private fun createServerDependencies(): Map<String, Map<String, Any?>> = buildMap {
        // `load` tells when the other plugin loads, not this one
        for (name in loadBefore.getOrElse(emptyList())) {
            put(name, mapOf("load" to "AFTER", "required" to false, "join-classpath" to false))
        }
        for (name in softDepend.getOrElse(emptyList())) {
            put(name, mapOf("load" to "BEFORE", "required" to false))
        }
        for (name in depend.getOrElse(emptyList())) {
            put(name, mapOf("load" to "BEFORE", "required" to true))
        }
        for (dependency in serverDependencies) {
            put(dependency.name, get(dependency.name).orEmpty() + dependency.toMap())
        }
    }

    /**
     * The plugins that the server doesn't enable this one without.
     */
    internal fun findRequiredPlugins(): Set<String> =
        depend.getOrElse(emptyList()).toSet() + serverDependencies.filter { it.required.getOrElse(true) }.map { it.name }

    /**
     * The plugins that this one also works without.
     */
    internal fun findOptionalPlugins(): Set<String> =
        softDepend.getOrElse(emptyList()).toSet() + serverDependencies.map { it.name } - findRequiredPlugins()
}
