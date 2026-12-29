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

package io.typst.spigradle.release

import io.typst.spigradle.docs.DocVersion
import io.typst.spigradle.docs.DocVersions
import kotlin.test.Test
import kotlin.test.assertEquals

class DocVersionsTest {
    private val versions = DocVersions(
        listOf(
            DocVersion.ofModule("io.typst:paper-catalog", "1.2.0"),
            DocVersion.ofPlugin("io.typst.spigradle.paper", "5.1.0"),
            DocVersion("Gradle", "--gradle-version ", "9.9.4"),
        )
    )

    private val outdated = """
        from("io.typst:paper-catalog:1.0.0")
        from('io.typst:paper-catalog:1.0.0-SNAPSHOT')
        id("io.typst.spigradle.paper") version "5.0.0"
        id 'io.typst.spigradle.paper' version '5.0.0' // 5.0.0 or higher
        gradlew wrapper --gradle-version 9.0 --distribution-type all
        Get io.typst:paper-catalog:1.0.0.
    """.trimIndent()

    private val updated = """
        from("io.typst:paper-catalog:1.2.0")
        from('io.typst:paper-catalog:1.2.0')
        id("io.typst.spigradle.paper") version "5.1.0"
        id 'io.typst.spigradle.paper' version '5.1.0' // 5.0.0 or higher
        gradlew wrapper --gradle-version 9.9.4 --distribution-type all
        Get io.typst:paper-catalog:1.2.0.
    """.trimIndent()

    @Test
    fun `replaces only the versions, and can do it again`() {
        assertEquals(updated, versions.update(outdated))
        assertEquals(updated, versions.update(updated))
        assertEquals(emptyList(), versions.check(mapOf("README.md" to updated)))
    }

    @Test
    fun `leaves what only looks similar`() {
        val others = """
            from("io.typst:spigot-catalog:1.1.1")
            from("my.io.typst:paper-catalog:1.0.0")
            id("io.typst.spigradle.paper-base")
            id("io.typst.spigradle.paper") version libs.versions.spigradle
            alias(papers.plugins.paper) // 4.2.0
        """.trimIndent()
        assertEquals(others, versions.update(others))
    }

    @Test
    fun `tells where a version is outdated`() {
        assertEquals(
            listOf("docs/a.md:1 is outdated, it has to be: from(\"io.typst:paper-catalog:1.2.0\")"),
            versions.check(mapOf("README.md" to updated, "docs/a.md" to "from(\"io.typst:paper-catalog:1.0.0\")"))
        )
    }

    @Test
    fun `tells if a version isn't written in the expected way anymore`() {
        val changed = updated.replace("--gradle-version 9.9.4", "--gradle-version=9.9.4")
        assertEquals(
            listOf("No doc has a version of Gradle that can be updated"),
            versions.check(mapOf("README.md" to changed))
        )
    }

    @Test
    fun `tells about a version that nothing updates`() {
        val lines = """
            id("io.typst.spigradle.velocity") version "5.0.0"
            from("io.typst:spigot-catalog:1.1.1")
        """.trimIndent()
        val docs = mapOf("README.md" to updated, "docs/a.md" to lines)
        assertEquals(
            listOf(
                "docs/a.md:1 has a version that nothing updates: id(\"io.typst.spigradle.velocity\") version \"5.0.0\"",
                "docs/a.md:2 has a version that nothing updates: from(\"io.typst:spigot-catalog:1.1.1\")",
            ),
            versions.check(docs)
        )
        assertEquals(emptyList(), versions.check(docs, historical = setOf("docs/a.md")))
    }
}
