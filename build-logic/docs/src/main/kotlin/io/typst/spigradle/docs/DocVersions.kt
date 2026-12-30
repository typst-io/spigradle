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

package io.typst.spigradle.docs

/**
 * Finds a version in the docs by what is written in front of it, which stays when the version is replaced.
 *
 * @property name what the version is of
 * @param before the regular expression of what comes right before the version
 */
class DocVersion(val name: String, before: String, val version: String) {
    private val regex = Regex("($before)($VERSION)")

    fun isIn(text: String): Boolean = regex.containsMatchIn(text)

    fun update(text: String): String = regex.replace(text) { it.groupValues[1] + version }

    companion object {
        internal const val VERSION = """\d[\w.\-]*\w"""

        /**
         * e.g. `from("io.typst:paper-catalog:1.0.0")`
         */
        fun ofModule(module: String, version: String): DocVersion =
            DocVersion(module, """(?<![\w.\-])${Regex.escape(module)}:""", version)

        /**
         * e.g. `id("io.typst.spigradle.paper") version "5.0.0"`, in Kotlin or Groovy
         */
        fun ofPlugin(id: String, version: String): DocVersion =
            DocVersion(id, """\bid ?\(?["']${Regex.escape(id)}["']\)? version ["']""", version)
    }
}

/**
 * The versions that all the docs have to show.
 */
class DocVersions(private val versions: List<DocVersion>) {
    /**
     * Replaces the versions in [text]. The rest of it isn't touched.
     */
    fun update(text: String): String = versions.fold(text) { updated, version -> version.update(updated) }

    /**
     * @param docs the name of a file to its text
     * @param historical the names of the ones that also tell about old versions on purpose
     * @return what is wrong in each place, empty if all of them are right
     */
    fun check(docs: Map<String, String>, historical: Set<String> = emptySet()): List<String> {
        val outdated = docs.flatMap { (name, text) ->
            text.lines().zip(update(text).lines()).withIndex().filter { (_, it) -> it.first != it.second }
                .map { (i, it) -> "$name:${i + 1} is outdated, it has to be: ${it.second.trim()}" }
        }
        // otherwise nobody would notice that a version isn't updated anymore, since the docs write it in another way
        val unused = versions.filter { version -> docs.values.none { version.isIn(it) } }
            .map { "No doc has a version of ${it.name} that can be updated" }
        val unknown = (docs - historical).flatMap { (name, text) ->
            text.lines().withIndex().filter { (_, line) -> isUnknown(line) }
                .map { (i, line) -> "$name:${i + 1} has a version that nothing updates: ${line.trim()}" }
        }
        return outdated + unused + unknown
    }

    /**
     * Whether [line] has a version of Spigradle or its catalogs that isn't one of [versions].
     */
    private fun isUnknown(line: String): Boolean = OWN_VERSION.containsMatchIn(line) && versions.none { it.isIn(line) }

    private companion object {
        val OWN_VERSION = Regex("""io\.typst(\.spigradle[\w.\-]*["')]+ version ["']|:[\w\-]+-catalog:)${DocVersion.VERSION}""")
    }
}
