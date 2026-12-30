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

package io.typst.scenario.standalone

import io.typst.spigradle.core.YamlValue
import io.typst.spigradle.core.detection.DetectionContext
import io.typst.spigradle.core.detection.addClassFile
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * A plugin that the scenarios test.
 *
 * @param mainClass the class that was found because the [jar] has no `plugin.yml`, or null if it has one
 */
internal data class TestedPlugin(val name: String, val jar: File, val mainClass: String? = null) {
    /**
     * Writes the plugin to [target], with a `plugin.yml` if it has none.
     *
     * @param version the version of Minecraft
     */
    fun writeTo(target: File, version: String) {
        if (mainClass == null) {
            jar.copyTo(target, overwrite = true)
            return
        }
        ZipFile(jar).use { source ->
            ZipOutputStream(target.outputStream().buffered()).use { out ->
                for (entry in source.entries()) {
                    out.putNextEntry(ZipEntry(entry.name))
                    source.getInputStream(entry).use { it.copyTo(out) }
                    out.closeEntry()
                }
                out.putNextEntry(ZipEntry(DESCRIPTIONS.first()))
                // without the version of the API, the server loads it as a plugin made for 1.12
                val api = version.split(".").take(2).joinToString(".")
                out.write("name: $name\nversion: '0'\nmain: $mainClass\napi-version: '$api'\n".toByteArray())
                out.closeEntry()
            }
        }
    }

    companion object {
        private val DESCRIPTIONS = listOf("plugin.yml", "paper-plugin.yml")
        private const val SUPERCLASS = "org/bukkit/plugin/java/JavaPlugin"

        // of Gradle and Maven
        val BUILD_FOLDERS = listOf("build/libs", "target")

        /**
         * Finds the plugins that the user has named in the [arguments], or else the only one that is built in [folder].
         *
         * @return empty if none is named and none is built
         */
        fun find(folder: File, arguments: Arguments): List<TestedPlugin> {
            if (arguments.plugins.isNotEmpty()) {
                return arguments.plugins.map { path ->
                    val jar = folder.resolve(path)
                    if (!jar.isFile) throw SetupException("The plugin isn't built yet, or its path is wrong: $jar")
                    read(jar) ?: throw SetupException(
                        "$path isn't a plugin: it has no plugin.yml, and not exactly one public class that extends JavaPlugin"
                    )
                }
            }
            val plugins = BUILD_FOLDERS.flatMap { folder.resolve(it).listFiles().orEmpty().sorted() }
                .filter { it.isFile && it.extension == "jar" && !isByproduct(it.name) }
                .mapNotNull { read(it) }
            // a jar without a description may only be a part of the plugin
            val candidates = plugins.filter { it.mainClass == null }.ifEmpty { plugins }
            if (candidates.size > 1) {
                val paths = candidates.map { it.jar.relativeTo(folder).invariantSeparatorsPath }
                throw SetupException(
                    "There are several plugins to test: ${paths.joinToString(", ")}. Delete the old ones, or name the one " +
                            "to test: ${arguments.copy(plugins = paths.take(1)).toCommand()}"
                )
            }
            return candidates
        }

        private fun isByproduct(name: String): Boolean =
            name.endsWith("-sources.jar") || name.endsWith("-javadoc.jar") ||
                    name.startsWith("original-") // what the shade plugin of Maven leaves

        private fun read(jar: File): TestedPlugin? = try {
            ZipFile(jar).use { zip ->
                val description = DESCRIPTIONS.firstNotNullOfOrNull { zip.getEntry(it) }
                if (description != null) {
                    val text = zip.getInputStream(description).use { it.readBytes() }.decodeToString()
                    TestedPlugin(YamlValue.parse(text).get("name").value?.toString() ?: jar.nameWithoutExtension, jar)
                } else {
                    findMainClass(zip)?.let { TestedPlugin(it.substringAfterLast('.'), jar, it) }
                }
            }
        } catch (e: ZipException) {
            throw SetupException("$jar is broken: ${e.message}")
        }

        private fun findMainClass(zip: ZipFile): String? {
            var context = DetectionContext()
            for (entry in zip.entries()) {
                if (!entry.name.endsWith(".class") || entry.name.startsWith("META-INF/")) continue
                try {
                    context = zip.getInputStream(entry).use { context.addClassFile(it) }
                } catch (_: RuntimeException) {
                    // it isn't a class, or one of a newer Java than ASM knows
                }
            }
            return context.findMainClassCandidates(SUPERCLASS).singleOrNull()?.name?.replace('/', '.')
        }
    }
}
