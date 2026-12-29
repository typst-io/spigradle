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

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Pure parsing helpers for the remote version sources, kept free of IDE APIs so they can be unit tested.
 */
object VersionParsers {
    private val json = Json { ignoreUnknownKeys = true }
    private val versionTag = Regex("<version>\\s*([^<\\s]+)\\s*</version>")
    private val releaseTag = Regex("<release>\\s*([^<\\s]+)\\s*</release>")
    private val preReleaseMarker = Regex("(?i)(-pre|-rc|pre-release|release-candidate|snapshot|alpha|beta|experimental|w\\d+[a-z])")
    private val stableTriple = Regex("^\\d+\\.\\d+(\\.\\d+)?$")
    private const val OLDEST_PAPER_API = "1.9"

    /** All `<version>` entries of a `maven-metadata.xml`, in document order. */
    fun mavenMetadataVersions(xml: String): List<String> =
        versionTag.findAll(xml).map { it.groupValues[1] }.distinct().toList()

    fun mavenMetadataRelease(xml: String): String? = releaseTag.find(xml)?.groupValues?.get(1)

    /**
     * Minecraft versions from `https://fill.papermc.io/v3/projects/{project}`, without the ones that have no `paper-api`.
     * The API groups versions by family (newest family first, newest version first in a family).
     */
    fun fillProjectVersions(text: String): List<String> {
        val root = json.parseToJsonElement(text).jsonObject
        val versions = root["versions"] as? JsonObject ?: return emptyList()
        val all = versions.values.flatMap { family ->
            (family as? JsonArray).orEmpty().mapNotNull { it.jsonPrimitive.contentOrNull }
        }
        return all.distinct().filter { MinecraftVersionComparator.compare(it, OLDEST_PAPER_API) >= 0 }
            .sortedWith(MinecraftVersionComparator.reversed())
    }

    /** `java.version.minimum` from `https://fill.papermc.io/v3/projects/paper/versions/{version}`. */
    fun fillJavaMinimum(text: String): Int? {
        val root = json.parseToJsonElement(text).jsonObject
        val version = root["version"]?.jsonObject ?: return null
        return version["java"]?.jsonObject?.get("version")?.jsonObject?.get("minimum")?.jsonPrimitive?.intOrNull
    }

    fun isMinecraftPreRelease(version: String): Boolean = preReleaseMarker.containsMatchIn(version)

    fun isStableLibraryVersion(version: String): Boolean = stableTriple.matches(version)

    /**
     * Picks the `paper-api` artifact version that matches a Minecraft version.
     * Since 26.1 Paper publishes `<mc>.build.<n>-<channel>`; before that `<mc>-R0.1-SNAPSHOT`.
     */
    fun paperApiVersionFor(minecraftVersion: String, apiVersions: List<String>): String? {
        val buildPrefix = "$minecraftVersion.build."
        val builds = apiVersions.filter { it.startsWith(buildPrefix) }
        if (builds.isNotEmpty()) {
            return builds.maxByOrNull { buildNumber(it.removePrefix(buildPrefix)) }
        }
        val snapshot = "$minecraftVersion-R0.1-SNAPSHOT"
        return snapshot.takeIf { it in apiVersions }
    }

    private fun buildNumber(suffix: String): Int = suffix.takeWhile { it.isDigit() }.toIntOrNull() ?: -1

    /** Directory listing of `org/mockbukkit/mockbukkit/` on Maven Central: `mockbukkit-v1.21/`, `mockbukkit-v26.3/`... */
    fun mockBukkitArtifacts(html: String): List<String> =
        Regex("href=\"(mockbukkit-v[0-9.]+)/\"").findAll(html).map { it.groupValues[1] }.distinct().toList()

    /**
     * Chooses the MockBukkit artifact that is closest to the given Minecraft version, preferring the newest artifact
     * that does not target a newer game version.
     */
    fun bestMockBukkitArtifact(minecraftVersion: String, artifacts: List<String>): String? {
        if (artifacts.isEmpty()) return null
        val byVersion = artifacts.associateBy { it.removePrefix("mockbukkit-v") }
        val target = minecraftVersion.substringBefore('-')
        byVersion[target]?.let { return it }
        val notNewer = byVersion.keys.filter { MinecraftVersionComparator.compare(it, target) <= 0 }
        val chosen = notNewer.maxWithOrNull(MinecraftVersionComparator)
            ?: byVersion.keys.minWithOrNull(MinecraftVersionComparator)
        return chosen?.let { byVersion[it] }
    }

    fun maxStable(versions: Collection<String>): String? =
        versions.filter { isStableLibraryVersion(it) }.maxWithOrNull(MinecraftVersionComparator)

    fun sortedDescending(versions: Collection<String>): List<String> =
        versions.distinct().sortedWith(MinecraftVersionComparator.reversed())

    fun jsonArrayOfStrings(text: String): List<String> =
        json.parseToJsonElement(text).jsonArray.mapNotNull { it.jsonPrimitive.contentOrNull }
}

/**
 * Orders version strings by their numeric segments: `1.9 < 1.21 < 1.21.11 < 26.1`. A qualifier such as `-rc-1`
 * sorts before the plain release of the same numbers, and a snapshot before what it becomes.
 */
object MinecraftVersionComparator : Comparator<String> {
    private const val SNAPSHOT = "SNAPSHOT"

    override fun compare(a: String, b: String): Int {
        val (an, aq) = split(a)
        val (bn, bq) = split(b)
        for (i in 0 until maxOf(an.size, bn.size)) {
            val c = an.getOrElse(i) { 0 }.compareTo(bn.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        return when {
            aq.isEmpty() && bq.isEmpty() -> 0
            aq.isEmpty() -> 1
            bq.isEmpty() -> -1
            else -> {
                val c = compareQualifier(withoutSnapshot(aq), withoutSnapshot(bq))
                if (c != 0) c else isSnapshot(bq).compareTo(isSnapshot(aq))
            }
        }
    }

    private fun isSnapshot(qualifier: String): Boolean = qualifier.endsWith(SNAPSHOT)

    private fun withoutSnapshot(qualifier: String): String = qualifier.removeSuffix(SNAPSHOT).trimEnd('-')

    private fun split(version: String): Pair<List<Int>, String> {
        val numeric = version.takeWhile { it.isDigit() || it == '.' }.trimEnd('.')
        val qualifier = version.removePrefix(numeric).trimStart('-', '.')
        return numeric.split('.').mapNotNull { it.toIntOrNull() } to qualifier
    }

    private fun compareQualifier(a: String, b: String): Int {
        val an = Regex("\\d+").findAll(a).map { it.value.toInt() }.toList()
        val bn = Regex("\\d+").findAll(b).map { it.value.toInt() }.toList()
        val ap = a.filter { it.isLetter() }
        val bp = b.filter { it.isLetter() }
        if (ap != bp) return ap.compareTo(bp)
        for (i in 0 until maxOf(an.size, bn.size)) {
            val c = an.getOrElse(i) { 0 }.compareTo(bn.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        return 0
    }
}
