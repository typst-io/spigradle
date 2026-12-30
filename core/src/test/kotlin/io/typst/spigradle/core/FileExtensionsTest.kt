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
package io.typst.spigradle.core

import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FileExtensionsTest {
    @TempDir
    lateinit var dir: Path

    private fun fileNames(): List<String> = Files.list(dir).use { files -> files.map { "${it.fileName}" }.toList() }

    @Test
    fun `file is kept when its replacement fails to be written`() {
        val target = dir.resolve("launch.json")
        Files.writeString(target, "old")

        assertFailsWith<IOException> {
            replaceFile(target) {
                Files.writeString(it, "ne")
                throw IOException("disk is full")
            }
        }

        assertEquals("old", Files.readString(target))
        assertEquals(listOf("launch.json"), fileNames())
    }

    @Test
    fun `file is replaced only if the content differs`() {
        val target = dir.resolve("agent.jar")

        assertTrue(replaceFileIfChanged(target, "a".toByteArray()))
        assertFalse(replaceFileIfChanged(target, "a".toByteArray()))
        assertTrue(replaceFileIfChanged(target, "b".toByteArray()))
        assertEquals("b", Files.readString(target))
        assertEquals(listOf("agent.jar"), fileNames())
    }

    @Test
    fun `remote path can't lead out of the directory`() {
        for (base in listOf(dir, Path.of("libraries"))) {
            assertEquals(base.resolve("org/a.jar"), base.resolveInside("org/a.jar"))
            for (path in listOf("../a.jar", "org/../../a.jar", "", ".", "..", dir.resolveSibling("a.jar").toString())) {
                assertFailsWith<IllegalStateException>(path) { base.resolveInside(path) }
            }
        }
    }
}
