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

package io.typst.spigradle.intellij.versions

import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.util.io.HttpRequests
import io.typst.spigradle.intellij.wizard.Platform
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.runInterruptible
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Fetches the version lists the wizard and the preview need, straight from the publishing repositories, so the newest
 * release can always be picked. Every response is cached in memory for a while and the last good copy is kept on disk,
 * which lets the wizard keep working offline.
 */
@Service(Service.Level.APP)
class SpigradleVersionService(private val scope: CoroutineScope) {
    private val inFlight = ConcurrentHashMap<String, CachedRequest>()

    private class CachedRequest(val createdAt: Long, val value: Deferred<String?>)

    /** Minecraft (or proxy API) versions for a platform, newest first. */
    suspend fun platformVersions(platform: Platform): List<String> = when (platform) {
        Platform.PAPER -> fetch(PAPER_FILL)?.let { runCatching { VersionParsers.fillProjectVersions(it) }.getOrNull() }
            ?.takeIf { it.isNotEmpty() } ?: Fallbacks.paperVersions

        Platform.BUNGEECORD -> {
            val releases = fetch(BUNGEE_RELEASES)?.let(VersionParsers::mavenMetadataVersions).orEmpty()
            val snapshots = fetch(BUNGEE_SNAPSHOTS)?.let(VersionParsers::mavenMetadataVersions).orEmpty()
            VersionParsers.sortedDescending(releases + snapshots).ifEmpty { Fallbacks.bungeeVersions }
        }

        Platform.NUKKIT -> fetch(NUKKIT_SNAPSHOTS)?.let(VersionParsers::mavenMetadataVersions)
            ?.let(VersionParsers::sortedDescending)?.ifEmpty { null } ?: Fallbacks.nukkitVersions
    }

    /** The version to preselect: the newest stable one, or the catalog default for NukkitX whose 2.x line is experimental. */
    fun defaultPlatformVersion(platform: Platform, versions: List<String>): String? = when (platform) {
        Platform.PAPER -> versions.firstOrNull { !VersionParsers.isMinecraftPreRelease(it) } ?: versions.firstOrNull()
        Platform.BUNGEECORD -> versions.firstOrNull { !it.endsWith("-SNAPSHOT") } ?: versions.firstOrNull()
        Platform.NUKKIT -> versions.firstOrNull { it == Fallbacks.NUKKIT_DEFAULT } ?: versions.firstOrNull()
    }

    suspend fun spigradleVersions(): List<String> =
        fetch(SPIGRADLE_MARKER)?.let(VersionParsers::mavenMetadataVersions)
            ?.let(VersionParsers::sortedDescending)?.ifEmpty { null } ?: listOf(Fallbacks.SPIGRADLE)

    /** The version of Spigradle to preselect: the newest stable one, a release candidate has to be chosen. */
    fun defaultSpigradleVersion(versions: List<String>): String? = VersionParsers.maxStable(versions) ?: versions.firstOrNull()

    suspend fun catalogVersion(platform: Platform): String =
        latestFromCentral("io.typst", platform.catalogArtifact) ?: Fallbacks.catalogs.getValue(platform)

    suspend fun commonCatalogVersion(): String = latestFromCentral("io.typst", "common-catalog") ?: Fallbacks.COMMON_CATALOG

    /** Resolves the Paper API coordinate for a Minecraft version (Paper moved groups at 1.17 and changed scheme at 26.1). */
    suspend fun paperApi(minecraftVersion: String): MavenCoordinate {
        val legacy = MinecraftVersionComparator.compare(minecraftVersion, "1.17") < 0
        if (legacy) {
            return MavenCoordinate("com.destroystokyo.paper", "paper-api", "$minecraftVersion-R0.1-SNAPSHOT")
        }
        val versions = fetch(PAPER_API_METADATA)?.let(VersionParsers::mavenMetadataVersions).orEmpty()
        val version = VersionParsers.paperApiVersionFor(minecraftVersion, versions)
            ?: if (MinecraftVersionComparator.compare(minecraftVersion, "26") >= 0) "$minecraftVersion.build.+"
            else "$minecraftVersion-R0.1-SNAPSHOT"
        return MavenCoordinate("io.papermc.paper", "paper-api", version)
    }

    /** Minimum Java version the Paper server needs for a Minecraft version. */
    suspend fun paperJavaVersion(minecraftVersion: String): Int =
        fetch("$PAPER_FILL/versions/$minecraftVersion")?.let { runCatching { VersionParsers.fillJavaMinimum(it) }.getOrNull() }
            ?: Fallbacks.javaFor(minecraftVersion)

    suspend fun kotlinVersion(): String =
        fetch(central("org.jetbrains.kotlin", "kotlin-gradle-plugin"))
            ?.let { VersionParsers.maxStable(VersionParsers.mavenMetadataVersions(it)) } ?: Fallbacks.KOTLIN

    suspend fun kotlinxSerializationVersion(): String =
        fetch(central("org.jetbrains.kotlinx", "kotlinx-serialization-json"))
            ?.let { VersionParsers.maxStable(VersionParsers.mavenMetadataVersions(it)) } ?: Fallbacks.KOTLINX_SERIALIZATION

    suspend fun gradlePluginVersion(pluginId: String, fallback: String): String {
        val path = pluginId.replace('.', '/')
        val url = "https://plugins.gradle.org/m2/$path/$pluginId.gradle.plugin/maven-metadata.xml"
        return fetch(url)?.let { VersionParsers.maxStable(VersionParsers.mavenMetadataVersions(it)) } ?: fallback
    }

    /** Latest stable release of a Maven Central artifact. */
    suspend fun latestFromCentral(group: String, artifact: String): String? =
        fetch(central(group, artifact))?.let { VersionParsers.maxStable(VersionParsers.mavenMetadataVersions(it)) }

    /** MockBukkit artifact closest to the given Minecraft version, e.g. `org.mockbukkit.mockbukkit:mockbukkit-v26.3:4.134.1`. */
    suspend fun mockBukkit(minecraftVersion: String): MavenCoordinate? {
        if (MinecraftVersionComparator.compare(minecraftVersion, "1.21") < 0) {
            val family = minecraftVersion.split('.').take(2).joinToString(".")
            val artifact = "MockBukkit-v$family"
            val version = latestFromCentral("com.github.seeseemelk", artifact) ?: return null
            return MavenCoordinate("com.github.seeseemelk", artifact, version)
        }
        val listing = fetch(MOCKBUKKIT_LISTING) ?: return null
        val artifact = VersionParsers.bestMockBukkitArtifact(minecraftVersion, VersionParsers.mockBukkitArtifacts(listing))
            ?: return null
        val version = latestFromCentral("org.mockbukkit.mockbukkit", artifact) ?: return null
        return MavenCoordinate("org.mockbukkit.mockbukkit", artifact, version)
    }

    /**
     * Downloads [url] once per [CACHE_TTL_MS]; concurrent callers share the request. On failure the copy persisted from
     * the last success is returned, or null when there is none.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun fetch(url: String): String? {
        val now = System.currentTimeMillis()
        val request = inFlight.compute(url) { _, existing ->
            val expired = existing == null || now - existing.createdAt > CACHE_TTL_MS ||
                (existing.value.isCompleted && existing.value.getCompleted() == null && now - existing.createdAt > RETRY_MS)
            if (expired) CachedRequest(now, scope.async(Dispatchers.IO) { download(url) }) else existing
        }!!
        return request.value.await()
    }

    /** Forgets the in-memory copies, so the next request goes to the network. */
    fun invalidate() {
        inFlight.clear()
    }

    private suspend fun download(url: String): String? {
        val key = PERSIST_PREFIX + url
        return try {
            val text = runInterruptible {
                HttpRequests.request(url)
                    .productNameAsUserAgent()
                    .connectTimeout(TimeUnit.SECONDS.toMillis(10).toInt())
                    .readTimeout(TimeUnit.SECONDS.toMillis(20).toInt())
                    .readString()
            }
            if (text.length <= MAX_PERSISTED_LENGTH) {
                PropertiesComponent.getInstance().setValue(key, text)
            }
            text
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            LOG.info("Could not fetch $url: ${e.message}")
            PropertiesComponent.getInstance().getValue(key)
        }
    }

    companion object {
        private val LOG = logger<SpigradleVersionService>()

        private const val CACHE_TTL_MS = 30L * 60 * 1000
        private const val RETRY_MS = 15L * 1000
        private const val PERSIST_PREFIX = "io.typst.spigradle.cache:"
        private const val MAX_PERSISTED_LENGTH = 256 * 1024

        const val PAPER_FILL = "https://fill.papermc.io/v3/projects/paper"
        const val PAPER_API_METADATA = "https://repo.papermc.io/repository/maven-public/io/papermc/paper/paper-api/maven-metadata.xml"
        const val BUNGEE_RELEASES = "https://repo1.maven.org/maven2/net/md-5/bungeecord-api/maven-metadata.xml"
        const val BUNGEE_SNAPSHOTS = "https://central.sonatype.com/repository/maven-snapshots/net/md-5/bungeecord-api/maven-metadata.xml"
        const val BUNGEE_SNAPSHOT_REPOSITORY = "https://central.sonatype.com/repository/maven-snapshots/"
        const val NUKKIT_SNAPSHOTS = "https://repo.opencollab.dev/maven-snapshots/cn/nukkit/nukkit/maven-metadata.xml"
        const val SPIGRADLE_MARKER =
            "https://plugins.gradle.org/m2/io/typst/spigradle/paper/io.typst.spigradle.paper.gradle.plugin/maven-metadata.xml"
        const val MOCKBUKKIT_LISTING = "https://repo1.maven.org/maven2/org/mockbukkit/mockbukkit/"

        fun central(group: String, artifact: String): String =
            "https://repo1.maven.org/maven2/${group.replace('.', '/')}/$artifact/maven-metadata.xml"

        fun getInstance(): SpigradleVersionService = ApplicationManager.getApplication().service()
    }
}

data class MavenCoordinate(val group: String, val artifact: String, val version: String) {
    val notation: String get() = "$group:$artifact:$version"
    override fun toString(): String = notation

    companion object {
        /** Parses `group:artifact:version`, ignoring classifiers. */
        fun parse(notation: String): MavenCoordinate? {
            val parts = notation.trim().split(':')
            if (parts.size < 3 || parts.any { it.isBlank() }) return null
            return MavenCoordinate(parts[0], parts[1], parts[2])
        }
    }
}

/** Values used when a source cannot be reached and nothing was cached yet. */
object Fallbacks {
    // the first version with the plugin and the catalog of Paper
    const val SPIGRADLE = "5.0.0"
    val catalogs = mapOf(Platform.PAPER to "1.0.0", Platform.BUNGEECORD to "1.1.1", Platform.NUKKIT to "1.1.1")
    const val COMMON_CATALOG = "1.1.0"
    const val KOTLIN = "2.4.20"
    const val KOTLINX_SERIALIZATION = "1.11.0"
    const val IDEA_EXT = "1.4.1"
    const val FOOJAY = "1.0.0"
    const val SHADOW = "9.3.0"
    const val NUKKIT_DEFAULT = "1.0-SNAPSHOT"

    val paperVersions = listOf("26.4.1", "26.3", "26.2", "26.1.2", "1.21.11", "1.21.10", "1.21.8", "1.21.4", "1.20.6", "1.20.4", "1.19.4", "1.18.2", "1.16.5", "1.12.2")
    val bungeeVersions = listOf("26.1-R0.1-SNAPSHOT", "1.21-R0.4", "1.21-R0.3", "1.20-R0.2")
    val nukkitVersions = listOf("2.0.0-SNAPSHOT", NUKKIT_DEFAULT)

    val typstLibraries = mapOf(
        "command" to "3.2.0",
        "view" to "11.0.1",
        "inventory" to "2.7.6",
        "bukkit-kotlin-serialization" to "4.0.3",
    )

    /** Java requirement by Minecraft version, matching what PaperMC publishes. */
    fun javaFor(minecraftVersion: String): Int = when {
        MinecraftVersionComparator.compare(minecraftVersion, "26") >= 0 -> 25
        MinecraftVersionComparator.compare(minecraftVersion, "1.20.5") >= 0 -> 21
        MinecraftVersionComparator.compare(minecraftVersion, "1.18") >= 0 -> 17
        MinecraftVersionComparator.compare(minecraftVersion, "1.17") >= 0 -> 16
        else -> 8
    }
}
