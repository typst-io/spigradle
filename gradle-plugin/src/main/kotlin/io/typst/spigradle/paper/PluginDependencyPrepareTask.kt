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

import io.typst.spigradle.DependencyResolutionResult
import io.typst.spigradle.core.YamlValue
import io.typst.spigradle.core.encodePathSegment
import io.typst.spigradle.core.fetchHttpGetAsString
import io.typst.spigradle.core.fetchHttpGetToFile
import org.gradle.api.DefaultTask
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedArtifactResult
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.logging.LogLevel
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider
import org.gradle.api.provider.SetProperty
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.UntrackedTask
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.net.URI
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.util.jar.JarInputStream

/**
 * Prepares plugin dependencies for the debug server environment.
 *
 * This task automatically resolves and provisions plugin dependencies needed by the plugin
 * being developed. It attempts to acquire each dependency plugin through two methods:
 *
 * 1. **From Gradle classpath**: If the dependency is already configured in the project's
 *    `compileClasspath` as a file-based dependency(file() or fileTree()), it will be copied directly.
 * 2. **From SpigotMC**: If not found in the classpath, the task searches for the plugin on
 *    SpigotMC (via the Spiget API) and downloads the most popular matching resource.
 *
 * Each dependency is saved into the [outputDir] (typically `plugins/`) with the filename
 * `{name}.jar`, where `{name}` matches the plugin name declared in its `plugin.yml`.
 *
 * **Execution flow:**
 * 1. Skips execution if no plugin names are configured
 * 2. Skips execution if all plugin JARs already exist in [outputDir]
 * 3. Scans the project's `compileClasspath` to find JARs with matching plugin.yml names
 * 4. For each plugin in [pluginNames]:
 *    - Skips if the file already exists
 *    - Copies from classpath if found there
 *    - Otherwise, searches SpigotMC via Spiget API and downloads the most popular match
 *    - Validates the downloaded plugin.yml name matches the expected name
 *    - Logs SUCCESS, SKIPPED, or FAILED status for each plugin
 *
 * **Important behaviors:**
 * - This task does NOT overwrite existing files; you can manually place plugin JARs if needed
 * - Plugin names are sourced from the `depend` and `softDepend` configuration in your plugin.yml
 * - The task validates that downloaded plugins have the correct name in their plugin.yml
 * - Uses the `compileClasspath` configuration to search for plugin JARs
 * - The plugins that are built in the same build, and those of `runPaperOnly`, are copied by `copyArtifactJar`, so only what they
 *   depend on is prepared
 */
// it checks the jars by itself, and Gradle can't read what the plugins of a running server have locked, e.g. a database
@UntrackedTask(because = "The server and its plugins also write into the output directory")
abstract class PluginDependencyPrepareTask : DefaultTask() {
    init {
        group = "spigradle debug"
        description = "Prepare plugin dependencies"
        downloadSoftDepend.convention(false)
    }

    /**
     * List of plugin names to prepare (e.g., `["Vault", "WorldEdit"]`).
     *
     * These names should match the plugin names defined in each dependency's `plugin.yml`.
     * Typically populated from the `depend` and `softDepend` configuration of the
     * project's Paper plugin.
     */
    @get:Input
    abstract val pluginNames: SetProperty<String>

    @get:Input
    abstract val downloadSoftDepend: Property<Boolean>

    /**
     * Local file dependency JARs (neither from a repository nor a project) to look up plugins from.
     *
     * See [localJarFiles] to filter resolved artifacts.
     */
    @get:Classpath
    abstract val localPluginFiles: ConfigurableFileCollection

    /**
     * The JARs of the other plugins that `copyArtifactJar` copies, e.g. those of `runPaperOnly`.
     *
     * They are never prepared, but the plugins that they depend on are.
     */
    @get:Classpath
    abstract val debugPluginFiles: ConfigurableFileCollection

    /**
     * The name of the plugin of the project. It's never prepared, even if one of [debugPluginFiles] depends on it.
     */
    @get:Input
    @get:Optional
    abstract val pluginName: Property<String>

    /**
     * The output directory where plugin dependency JARs will be placed.
     *
     * This is typically the `plugins/` directory in the debug server folder
     * (e.g., `.gradle/spigradle-debug/paper/plugins/`).
     */
    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun prepare() {
        // don't recursively for soft depend?
        val downloadSoftDepends = downloadSoftDepend.get()
        fun findDepends(plugin: PreparedPlugin): Set<String> =
            if (downloadSoftDepends) plugin.depends + plugin.softDepends else plugin.depends

        val debugPlugins = debugPluginFiles.mapNotNull { file ->
            tryParse(file) { parsePluginDependency(file, local = true) }
        }
        // `copyArtifactJar` copies them
        val copiedPluginNames = debugPlugins.map { it.name }.toSet() + setOfNotNull(pluginName.orNull)
        val thePluginNames = pluginNames.get() + debugPlugins.flatMap { findDepends(it) } - copiedPluginNames
        if (thePluginNames.isEmpty()) {
            logger.log(LogLevel.LIFECYCLE, "SKIPPED: no dependencies configured")
            return
        }

        // fetch all plugins from classpath
        val pluginFiles = mutableMapOf<String, File>()

        for (file in localPluginFiles) {
            val pluginName = tryParse(file) { parsePluginDependency(file, local = true) }?.name
            if (pluginName != null) {
                pluginFiles[pluginName] = file
            }
        }

        // resolve the all plugin dependencies recursively, null if it isn't found
        val allPluginDependencies = mutableMapOf<String, PreparedPlugin?>()
        val allPluginDepends = thePluginNames.toMutableList()

        var index = 0
        while (index < allPluginDepends.size) {
            val name = allPluginDepends[index]
            if (name !in allPluginDependencies) {
                val dependency = findPluginDependency(name, pluginFiles[name])
                allPluginDependencies[name] = dependency
                if (dependency != null) {
                    // the jar in the output directory may have another name, which doesn't need one more jar then
                    allPluginDependencies.putIfAbsent(dependency.name, dependency)
                    allPluginDepends.addAll(findDepends(dependency) - copiedPluginNames)
                }
            }
            index++
        }

        val allPluginDependSet = allPluginDepends.toSet()
        logger.log(LogLevel.LIFECYCLE, "Preparing dependencies: ${allPluginDependSet.joinToString(", ", "[", "]")}")

        // skip if all of them were there before
        if (allPluginDependSet.all {
                allPluginDependencies[it]?.dependencyResolutionResult is DependencyResolutionResult.Exist
            }) {
            logger.log(LogLevel.LIFECYCLE, "SKIPPED: All files exists, skipping write $thePluginNames")
            return
        }

        val maxSize = allPluginDependSet.maxBy { it.length }.length
        for (name in allPluginDependSet) {
            val dependency = allPluginDependencies[name]
            val outputFile = findOutputFile(name)
            if (dependency != null && outputFile != null) {
                when (val result = dependency.dependencyResolutionResult) {
                    is DependencyResolutionResult.Exist -> {
                        logger.log(
                            LogLevel.LIFECYCLE,
                            "SKIPPED ${name.padEnd(maxSize)} : file already exists, skipping write."
                        )
                    }

                    is DependencyResolutionResult.LocalFile -> {
                        Files.copy(result.file.toPath(), outputFile.toPath())
                        logger.log(
                            LogLevel.LIFECYCLE,
                            "SUCCESS ${name.padEnd(maxSize)} : copied from classpath ${result.file.absolutePath}."
                        )
                    }

                    is DependencyResolutionResult.Remote -> {
                        logger.log(
                            LogLevel.LIFECYCLE,
                            "SUCCESS ${name.padEnd(maxSize)} : downloaded from SpigotMC ${result.uri}."
                        )
                    }
                }
            } else {
                logger.log(
                    LogLevel.WARN,
                    "FAILED  ${name.padEnd(maxSize)} : not found on the classpath or in Spiget search results. you can either put the JAR manually or declare it as a file dependency in Gradle."
                )
            }
        }
    }

    /**
     * The jar of the plugin [name] in [outputDir], or null if [name] isn't a plain file name: it may come from
     * the `plugin.yml` of a downloaded plugin, which must not decide where to write.
     */
    private fun findOutputFile(name: String): File? {
        val path = try {
            Path.of("${name}.jar")
        } catch (_: InvalidPathException) {
            return null
        }
        return if (path.root == null && path.nameCount == 1) outputDir.get().asFile.resolve(path.toString()) else null
    }

    /*
    Decides which file to parse, localFile or classpathFile.

    If there is an outputFile:
    - returns what is parsed from it
    - if nothing can be parsed, only takes it as existing
    If there is none:
    - tries to parse the classpathFile, and downloads the plugin if that fails

     */
    private fun findPluginDependency(name: String, classpathFile: File?): PreparedPlugin? {
        val outputFile = findOutputFile(name)
        if (outputFile == null) {
            logger.warn("Ignoring the plugin dependency '$name', it can't be the name of a file")
            return null
        }
        if (outputFile.isFile) {
            // never overwrite it, even if it can't be read, e.g. a Paper plugin has no plugin.yml
            return tryParse(outputFile) { parsePluginDependency(outputFile, local = false) }
                ?: PreparedPlugin(name, emptySet(), emptySet(), DependencyResolutionResult.Exist(outputFile))
        }
        return parsePluginDependency(classpathFile, local = true) ?: downloadPluginDependency(name, outputFile)
    }

    /**
     * Skips a jar that is broken or has a broken `plugin.yml`, the others may still be fine.
     */
    private fun tryParse(origin: Any, parse: () -> PreparedPlugin?): PreparedPlugin? =
        try {
            parse()
        } catch (ex: Exception) {
            logger.warn("Couldn't read the plugin.yml of $origin: ${ex.message}")
            null
        }

    /**
     * Downloads the first search result that is the plugin [name] into [destFile].
     *
     * The search also finds resources that only have [name] in their titles, e.g. `VaultChat` for `Vault`.
     */
    internal fun downloadPluginDependency(name: String, destFile: File, spigetApi: URI = SPIGET_API): PreparedPlugin? {
        val uri = spigetSearchUri(name, spigetApi)
        val results = try {
            YamlValue.parseJson(fetchHttpGetAsString(uri).body()).asList()?.take(MAX_SPIGET_CANDIDATES)
        } catch (ex: Exception) {
            logger.log(LogLevel.WARN, "Couldn't download the dependency: $name", ex)
            emptyList()
        } ?: emptyList()

        for (resultYaml in results) {
            logger.log(
                LogLevel.DEBUG, "Spiget query result: $resultYaml"
            )
            val idValue = resultYaml.get("id").value?.toString()?.toLongOrNull() ?: continue
            val downloadUri = spigetApi.resolve("resources/$idValue/download")
            logger.log(
                LogLevel.LIFECYCLE, "Downloading $name from SpigotMC, uri=${downloadUri}"
            )
            val dependency = try {
                downloadCandidate(name, downloadUri, destFile)
            } catch (ex: Exception) {
                // the others may still be fine
                logger.warn("Skipping a search result of $name, uri=${downloadUri}: ${ex.message}")
                null
            }
            if (dependency != null) {
                return dependency
            }
        }
        return null
    }

    /**
     * Downloads [uri] into [destFile] only if it's the plugin [name], otherwise returns null: a jar left in [destFile]
     * would be taken for the plugin from then on.
     */
    private fun downloadCandidate(name: String, uri: URI, destFile: File): PreparedPlugin? {
        // not a `.jar`, so a server never loads it
        val candidate = destFile.resolveSibling("${destFile.name}.candidate")
        try {
            fetchHttpGetToFile(uri, candidate.toPath())
            val dependency = FileInputStream(candidate).use {
                parsePluginDependency(it, DependencyResolutionResult.Remote(destFile, uri))
            }
            if (dependency?.name != name) {
                logger.info("Skipping a search result of $name, uri=${uri}: its plugin name is ${dependency?.name}")
                return null
            }
            Files.move(candidate.toPath(), destFile.toPath())
            return dependency
        } finally {
            Files.deleteIfExists(candidate.toPath())
        }
    }

    internal fun parsePluginDependency(xs: String, source: DependencyResolutionResult): PreparedPlugin? {
        val yaml = YamlValue.parse(xs)
        val name = yaml.get("name").value?.toString()
        val depends = yaml.get("depend").asList()?.mapNotNull { it.value?.toString() } ?: emptyList()
        val softDepends = yaml.get("softdepend").asList()?.mapNotNull { it.value?.toString() } ?: emptyList()
        return if (name != null) {
            PreparedPlugin(name, depends.toSet(), softDepends.toSet(), source)
        } else null
    }

    internal fun parsePluginDependency(
        input: InputStream,
        source: DependencyResolutionResult,
        charset: Charset = StandardCharsets.UTF_8,
    ): PreparedPlugin? =
        readPluginYaml(input, charset)?.let { parsePluginDependency(it, source) }

    // NOTE: file optional for convenience
    internal fun parsePluginDependency(
        file: File?,
        local: Boolean,
        charset: Charset = StandardCharsets.UTF_8,
    ): PreparedPlugin? {
        if (file == null || !file.isFile) {
            return null
        }
        val source = if (local) {
            DependencyResolutionResult.LocalFile(file)
        } else DependencyResolutionResult.Exist(file)
        return FileInputStream(file).use { parsePluginDependency(it, source, charset) }
    }

    companion object {
        // ResolvedArtifactResult can't be stored in the configuration cache, so keep only the files
        internal fun localJarFiles(artifacts: Provider<Set<ResolvedArtifactResult>>): Provider<List<File>> =
            artifacts.map { results ->
                results.filter {
                    val componentId = it.variant.owner
                    it.file.name.endsWith(".jar") &&
                            componentId !is ModuleComponentIdentifier &&
                            componentId !is ProjectComponentIdentifier
                }.map { it.file }
            }

        internal val SPIGET_API: URI = URI("https://api.spiget.org/v2/")

        /**
         * The number of the most downloaded search results to download, until one has the plugin name.
         * The rest are mostly forks or unrelated resources.
         */
        internal const val MAX_SPIGET_CANDIDATES = 3

        internal fun spigetSearchUri(name: String, spigetApi: URI = SPIGET_API): URI =
            spigetApi.resolve("search/resources/${encodePathSegment(name)}?field=name&sort=-downloads")

        internal fun readPluginYaml(input: InputStream, charset: Charset = StandardCharsets.UTF_8): String? {
            return JarInputStream(input).use { jin ->
                generateSequence { jin.nextJarEntry }
                    .firstOrNull { !it.isDirectory && it.name == "plugin.yml" }
                    ?: return null

                jin.bufferedReader(charset).readText()
            }
        }
    }
}
