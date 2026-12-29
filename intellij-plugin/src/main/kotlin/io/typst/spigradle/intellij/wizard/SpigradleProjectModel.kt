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

package io.typst.spigradle.intellij.wizard

import io.typst.spigradle.intellij.versions.MavenCoordinate

enum class Platform(
    val displayName: String,
    /** Plugin alias inside the platform catalog, e.g. `spigots.plugins.spigot`. */
    val pluginAlias: String,
    val catalogArtifact: String,
    val catalogName: String,
    /** The catalog version key overridden with the version picked in the wizard. */
    val apiVersionKey: String,
    val descriptionFile: String,
) {
    PAPER("Paper", "spigot", "spigot-catalog", "spigots", "spigot-api", "plugin.yml"),
    BUNGEECORD("BungeeCord", "bungee", "bungee-catalog", "bungees", "bungeecord", "bungee.yml"),
    NUKKIT("NukkitX", "nukkit", "nukkit-catalog", "nukkits", "nukkit", "plugin.yml");

    override fun toString(): String = displayName
}

enum class Language(val displayName: String, val sourceDir: String, val extension: String) {
    JAVA("Java", "java", "java"),
    KOTLIN("Kotlin", "kotlin", "kt");

    override fun toString(): String = displayName
}

/** typst-io libraries offered for Paper projects. */
enum class TypstLibrary(
    val displayName: String,
    val versionKey: String,
    /** The lowest Java release the published bytecode runs on. */
    val minJava: Int,
    val kotlinOnly: Boolean = false,
) {
    COMMAND("command", "command", 8),
    VIEW("view (GUI)", "view", 21),
    INVENTORY("inventory", "inventory", 11),
    SERIALIZATION("bukkit-serialization", "bukkit-kotlin-serialization", 11, kotlinOnly = true);

    /** Artifacts to add, as `io.typst` artifact names. */
    fun artifacts(language: Language): List<String> = when (this) {
        COMMAND -> if (language == Language.KOTLIN) listOf("command-bukkit", "command-kotlin") else listOf("command-bukkit")
        VIEW -> listOf(if (language == Language.KOTLIN) "view-bukkit-kotlin" else "view-bukkit")
        INVENTORY -> listOf(if (language == Language.KOTLIN) "inventory-bukkit-kotlin" else "inventory-bukkit")
        SERIALIZATION -> listOf("bukkit-kotlin-serialization")
    }

    /** Maven Central artifact used to look up the latest version. */
    val probeArtifact: String
        get() = when (this) {
            COMMAND -> "command-bukkit"
            VIEW -> "view-bukkit"
            INVENTORY -> "inventory-bukkit"
            SERIALIZATION -> "bukkit-kotlin-serialization"
        }
}

/** Everything needed to render a new Spigradle project. */
data class SpigradleProjectModel(
    val projectName: String,
    val groupId: String,
    val artifactId: String,
    val version: String,
    val platform: Platform,
    /** Minecraft version (Paper), proxy API version (BungeeCord) or Nukkit version. */
    val platformVersion: String,
    /** Paper API dependency; null for the other platforms. */
    val paperApi: MavenCoordinate?,
    val javaVersion: Int,
    val spigradleVersion: String,
    val catalogVersion: String,
    val commonCatalogVersion: String,
    val language: Language,
    val kotlinVersion: String,
    val mainClass: String,
    val description: String,
    val authors: List<String>,
    val website: String,
    val depend: List<String>,
    val softDepend: List<String>,
    /** plugin.yml `api-version` (Paper) or Nukkit `api`. */
    val apiVersion: String,
    val libraries: Map<TypstLibrary, String>,
    val kotlinxSerializationVersion: String,
    val debugServer: Boolean,
    val acceptEula: Boolean,
    val sampleCode: Boolean,
    val ideaExtVersion: String,
    val foojayVersion: String,
    val shadowVersion: String,
    /** Extra Maven repositories the picked versions need (e.g. Central snapshots for BungeeCord snapshots). */
    val extraRepositories: List<String> = emptyList(),
) {
    val packageName: String get() = mainClass.substringBeforeLast('.', "")
    val mainClassSimpleName: String get() = mainClass.substringAfterLast('.')
    val commandName: String get() = artifactId.lowercase().replace(Regex("[^a-z0-9_-]"), "").ifEmpty { "plugin" }

    /** Kotlin on BungeeCord/NukkitX has no library loader, so the standard library gets shaded. */
    val shadeKotlin: Boolean get() = language == Language.KOTLIN && platform != Platform.PAPER

    /** JUnit 6 of the common catalog needs Java 17, so an older toolchain could not resolve it. */
    val hasTests: Boolean get() = javaVersion >= 17
}
