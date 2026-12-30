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

package io.typst.spigradle.catalog

import org.gradle.api.GradleException

/**
 * A version like `1.2.3`, which is what Spigradle and its catalogs are released with.
 */
data class ReleaseVersion(val major: Int, val minor: Int, val patch: Int) : Comparable<ReleaseVersion> {
    fun next(change: CatalogChange): ReleaseVersion = when (change) {
        CatalogChange.MAJOR -> ReleaseVersion(major + 1, 0, 0)
        CatalogChange.MINOR -> ReleaseVersion(major, minor + 1, 0)
        CatalogChange.PATCH -> ReleaseVersion(major, minor, patch + 1)
    }

    override fun compareTo(other: ReleaseVersion): Int =
        compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch })

    override fun toString(): String = "$major.$minor.$patch"

    companion object {
        private val FORM = Regex("""(\d{1,9})\.(\d{1,9})\.(\d{1,9})""")

        /**
         * @return null if it's anything else, e.g. a snapshot or a release candidate
         */
        fun parse(text: String): ReleaseVersion? = FORM.matchEntire(text)?.destructured?.let { (major, minor, patch) ->
            ReleaseVersion(major.toInt(), minor.toInt(), patch.toInt())
        }
    }
}

/**
 * What a change of a catalog means for who uses it, from the smallest.
 */
enum class CatalogChange { PATCH, MINOR, MAJOR }

/**
 * What a TOML file of a version catalog contains, without its comments and its order.
 *
 * @property libraries the alias to the attributes, e.g. `group` and `version.ref`
 * @property plugins the alias to the attributes, e.g. `id` and `version.ref`
 */
data class CatalogContent(
    val versions: Map<String, String>,
    val libraries: Map<String, Map<String, String>>,
    val plugins: Map<String, Map<String, String>>,
) {
    /**
     * @return null if [newer] has the same content
     */
    fun findChange(newer: CatalogContent): CatalogChange? {
        if (this == newer) return null
        val spigradle = versions[SPIGRADLE]
        val newerSpigradle = newer.versions[SPIGRADLE]
        val changes = buildList {
            // a build that uses one of them breaks if it's gone or something else
            if (!newer.versions.keys.containsAll(versions.keys)
                || !newer.identifyLibraries().entries.containsAll(identifyLibraries().entries)
                || !newer.identifyPlugins().entries.containsAll(identifyPlugins().entries)
            ) add(CatalogChange.MAJOR)
            if (!versions.keys.containsAll(newer.versions.keys)
                || !libraries.keys.containsAll(newer.libraries.keys)
                || !plugins.keys.containsAll(newer.plugins.keys)
            ) add(CatalogChange.MINOR)
            // it brings the changes of Spigradle to who updates the catalog
            if (spigradle != null && newerSpigradle != null && spigradle != newerSpigradle) {
                add(findSpigradleChange(spigradle, newerSpigradle))
            }
            add(CatalogChange.PATCH)
        }
        return changes.max()
    }

    private fun identifyLibraries(): Map<String, String> = libraries.mapValues { (_, it) -> "${it["group"]}:${it["name"]}" }

    private fun identifyPlugins(): Map<String, String?> = plugins.mapValues { (_, it) -> it["id"] }

    companion object {
        const val SPIGRADLE: String = "spigradle"
        private val SECTION = Regex("""\[(\w+)]""")
        private val ENTRY = Regex("""([\w-]+(?:\.[\w-]+)*) *= *(.+)""")
        private val TEXT = Regex(""""([^"\\]*)"""")
        private val TABLE = Regex("""\{(.*)}""")
        private val ATTRIBUTE = Regex("""([\w.-]+) *= *"([^"\\]*)"""")

        private fun findSpigradleChange(old: String, new: String): CatalogChange {
            val from = parseSpigradle(old)
            val to = parseSpigradle(new)
            if (to < from) {
                throw CatalogVersionException(
                    "The published catalog already has Spigradle $from, but this one would go back to $to. " +
                            "Check spigradle.version in gradle.properties"
                )
            }
            return when {
                from.major != to.major -> CatalogChange.MAJOR
                from.minor != to.minor -> CatalogChange.MINOR
                else -> CatalogChange.PATCH
            }
        }

        internal fun parseSpigradle(version: String): ReleaseVersion = ReleaseVersion.parse(version)
            ?: throw CatalogVersionException("Spigradle $version isn't a release, everyone who updates the catalog would get it")

        /**
         * Reads what Gradle has generated. It fails at whatever else, instead of missing a change.
         */
        fun parse(toml: String): CatalogContent {
            val sections = mutableMapOf<String, MutableMap<String, String>>()
            var section: MutableMap<String, String>? = null
            for (line in toml.lineSequence().map { it.trim() }) {
                if (line.isEmpty() || line.startsWith("#")) continue
                val name = SECTION.matchEntire(line)?.groupValues?.get(1)
                if (name != null) {
                    section = sections.getOrPut(name) { mutableMapOf() }
                    continue
                }
                val (key, value) = ENTRY.matchEntire(line)?.destructured ?: throw unknown(line)
                (section ?: throw unknown(line))[key] = value
            }
            val unknownSections = sections.keys - setOf("metadata", "versions", "libraries", "plugins")
            if (unknownSections.isNotEmpty()) throw unknown(unknownSections.joinToString())
            fun read(name: String) = sections[name].orEmpty()
            return CatalogContent(
                read("versions").mapValues { (_, it) -> TEXT.matchEntire(it)?.groupValues?.get(1) ?: throw unknown(it) },
                read("libraries").mapValues { (_, it) -> parseTable(it) },
                read("plugins").mapValues { (_, it) -> parseTable(it) },
            )
        }

        private fun parseTable(text: String): Map<String, String> {
            val body = TABLE.matchEntire(text)?.groupValues?.get(1) ?: throw unknown(text)
            if (ATTRIBUTE.replace(body, "").any { it != ',' && it != ' ' }) throw unknown(text)
            return ATTRIBUTE.findAll(body).associate { it.groupValues[1] to it.groupValues[2] }
        }

        private fun unknown(text: String) = CatalogVersionException("Can't compare the catalogs, unknown TOML: $text")
    }
}

class CatalogVersionException(message: String) : GradleException(message)

/**
 * The newest release of a catalog that users can get.
 */
data class PublishedCatalog(val version: ReleaseVersion, val content: CatalogContent)

/**
 * The version that a catalog has to be published with.
 *
 * @property isPublished whether there is nothing to publish, since this version has the same content
 */
data class CatalogVersion(val version: ReleaseVersion, val isPublished: Boolean, val reason: String) {
    companion object {
        /**
         * @param current the version in `gradle.properties`, which is kept if it's right: someone may have chosen a higher one
         * @param published null if the catalog has never been published
         */
        fun find(current: String, content: CatalogContent, published: PublishedCatalog?): CatalogVersion {
            content.versions[CatalogContent.SPIGRADLE]?.let { CatalogContent.parseSpigradle(it) }
            val currentVersion = ReleaseVersion.parse(current)
                ?: throw CatalogVersionException("The version of the catalog isn't a release: $current")
            if (published == null) {
                return CatalogVersion(currentVersion, false, "it has never been published")
            }
            val change = published.content.findChange(content)
                ?: return CatalogVersion(published.version, true, "it has the same content as the published ${published.version}")
            // any other version is a typo, or the one of an old branch
            val allowed = CatalogChange.entries.filter { it >= change }.map { published.version.next(it) }
            val reason = "it has a ${change.name.lowercase()} change since the published ${published.version}"
            return CatalogVersion(if (currentVersion in allowed) currentVersion else allowed.first(), false, reason)
        }
    }
}
