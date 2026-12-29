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

package io.typst.spigradle.intellij

import io.typst.spigradle.intellij.versions.Fallbacks
import io.typst.spigradle.intellij.versions.MavenCoordinate
import io.typst.spigradle.intellij.versions.MinecraftVersionComparator
import io.typst.spigradle.intellij.versions.SpigradleVersionService
import io.typst.spigradle.intellij.versions.VersionParsers
import io.typst.spigradle.intellij.wizard.Platform
import io.typst.spigradle.intellij.wizard.SpigradleStep
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionParsersTest {
    @Test
    fun `versions sort by numeric segments with qualifiers before releases`() {
        val sorted = listOf("1.9", "26.1", "1.21.11", "1.21", "1.21.11-rc-1", "1.21.11-pre-2", "26.1.2", "1.8.8")
            .sortedWith(MinecraftVersionComparator)
        assertEquals(listOf("1.8.8", "1.9", "1.21", "1.21.11-pre-2", "1.21.11-rc-1", "1.21.11", "26.1", "26.1.2"), sorted)
    }

    @Test
    fun `fill versions are flattened newest first`() {
        val json = """{"project":{"id":"paper"},"versions":{"26.4":["26.4.1","26.4"],"1.21":["1.21.11","1.21.10-rc-1","1.21"],"1.9":["1.9.4"],"1.8":["1.8.8"]}}"""
        // There is no paper-api for 1.8.8.
        assertEquals(listOf("26.4.1", "26.4", "1.21.11", "1.21.10-rc-1", "1.21", "1.9.4"), VersionParsers.fillProjectVersions(json))
    }

    @Test
    fun `snapshots sort before their release`() {
        val sorted = listOf("1.21-R0.4", "1.21-R0.4-SNAPSHOT", "26.1-R0.1-SNAPSHOT", "1.21-R0.3", "1.0", "1.0-SNAPSHOT")
            .sortedWith(MinecraftVersionComparator)
        assertEquals(
            listOf("1.0-SNAPSHOT", "1.0", "1.21-R0.3", "1.21-R0.4-SNAPSHOT", "1.21-R0.4", "26.1-R0.1-SNAPSHOT"), sorted,
        )
    }

    @Test
    fun `stable versions are preselected`() {
        val service = SpigradleVersionService(CoroutineScope(Job()))
        val spigradle = VersionParsers.sortedDescending(listOf("4.1.3", "4.2.0", "5.0.0-rc.1"))
        assertEquals("5.0.0-rc.1", spigradle.first())
        assertEquals("4.2.0", service.defaultSpigradleVersion(spigradle))
        assertEquals("5.0.0-rc.1", service.defaultSpigradleVersion(listOf("5.0.0-rc.1")))
        assertNull(service.defaultSpigradleVersion(emptyList()))

        assertEquals("1.21-R0.4", service.defaultPlatformVersion(Platform.BUNGEECORD, Fallbacks.bungeeVersions))
        assertEquals("1.0-SNAPSHOT", service.defaultPlatformVersion(Platform.BUNGEECORD, listOf("1.0-SNAPSHOT")))
        assertEquals("26.3", service.defaultPlatformVersion(Platform.PAPER, listOf("26.4-rc-2", "26.3")))
    }

    @Test
    fun `api version has no pre-release suffix`() {
        mapOf(
            "26.4.1" to "26.4.1", "26.4-rc-2" to "26.4", "1.21.11" to "1.21", "1.21.11-rc3" to "1.21", "1.13-pre7" to "1.13", "" to "",
        ).forEach { (version, expected) ->
            assertEquals(version, expected, SpigradleStep.suggestApiVersion(Platform.PAPER, version))
        }
    }

    @Test
    fun `fill java minimum`() {
        val json = """{"version":{"id":"26.4.1","java":{"version":{"minimum":25},"flags":{"recommended":[]}}}}"""
        assertEquals(25, VersionParsers.fillJavaMinimum(json))
    }

    @Test
    fun `maven metadata`() {
        val xml = """
            <metadata><versioning><release>1.21-R0.4</release><versions>
              <version>1.20-R0.1</version><version>1.21-R0.4</version>
            </versions></versioning></metadata>
        """.trimIndent()
        assertEquals(listOf("1.20-R0.1", "1.21-R0.4"), VersionParsers.mavenMetadataVersions(xml))
        assertEquals("1.21-R0.4", VersionParsers.mavenMetadataRelease(xml))
    }

    @Test
    fun `pre-releases are recognized`() {
        listOf("1.21.11-rc-1", "1.21.11-pre-2", "26.1-snapshot-3", "25w14a", "26.4.1.build.74-alpha").forEach {
            assertTrue(it, VersionParsers.isMinecraftPreRelease(it))
        }
        listOf("1.21.11", "26.4.1", "1.8.8").forEach { assertFalse(it, VersionParsers.isMinecraftPreRelease(it)) }
    }

    @Test
    fun `paper api picks the newest build or the R0_1 snapshot`() {
        val versions = listOf(
            "1.21.11-R0.1-SNAPSHOT", "26.4.1.build.9-alpha", "26.4.1.build.74-alpha", "26.4.1.build.10-alpha", "26.4.build.3-alpha",
        )
        assertEquals("26.4.1.build.74-alpha", VersionParsers.paperApiVersionFor("26.4.1", versions))
        assertEquals("26.4.build.3-alpha", VersionParsers.paperApiVersionFor("26.4", versions))
        assertEquals("1.21.11-R0.1-SNAPSHOT", VersionParsers.paperApiVersionFor("1.21.11", versions))
        assertNull(VersionParsers.paperApiVersionFor("1.21.10", versions))
    }

    @Test
    fun `mockbukkit artifact closest to the game version`() {
        val html = """<a href="mockbukkit-v1.21/">mockbukkit-v1.21/</a> <a href="mockbukkit-v26.1.2/">x</a>
            <a href="mockbukkit-v26.2/">x</a> <a href="mockbukkit-v26.3/">x</a>"""
        val artifacts = VersionParsers.mockBukkitArtifacts(html)
        assertEquals(listOf("mockbukkit-v1.21", "mockbukkit-v26.1.2", "mockbukkit-v26.2", "mockbukkit-v26.3"), artifacts)
        assertEquals("mockbukkit-v26.3", VersionParsers.bestMockBukkitArtifact("26.4.1", artifacts))
        assertEquals("mockbukkit-v26.2", VersionParsers.bestMockBukkitArtifact("26.2", artifacts))
        assertEquals("mockbukkit-v1.21", VersionParsers.bestMockBukkitArtifact("1.21.11", artifacts))
        assertEquals("mockbukkit-v1.21", VersionParsers.bestMockBukkitArtifact("1.20.6", artifacts))
    }

    @Test
    fun `stable library versions`() {
        assertEquals("11.0.1", VersionParsers.maxStable(listOf("10.2.0", "11.0.1", "11.1.0-SNAPSHOT", "9.9")))
    }

    @Test
    fun `java versions by game version`() {
        assertEquals(25, Fallbacks.javaFor("26.4.1"))
        assertEquals(21, Fallbacks.javaFor("1.21.11"))
        assertEquals(21, Fallbacks.javaFor("1.20.5"))
        assertEquals(17, Fallbacks.javaFor("1.20.4"))
        assertEquals(16, Fallbacks.javaFor("1.17.1"))
        assertEquals(8, Fallbacks.javaFor("1.12.2"))
    }

    @Test
    fun `maven coordinates`() {
        val coordinate = MavenCoordinate.parse("io.papermc.paper:paper-api:1.21.11-R0.1-SNAPSHOT")!!
        assertEquals("io.papermc.paper", coordinate.group)
        assertEquals("paper-api", coordinate.artifact)
        assertEquals("1.21.11-R0.1-SNAPSHOT", coordinate.version)
        assertEquals("io.papermc.paper:paper-api:1.21.11-R0.1-SNAPSHOT", coordinate.notation)
        assertNull(MavenCoordinate.parse("not-a-coordinate"))
    }
}
