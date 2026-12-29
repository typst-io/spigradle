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

package io.typst.spigradle.debug

import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DebugFilesTest {
    @TempDir
    lateinit var dir: File

    private fun jar(fileName: String, pluginYaml: String?): File = dir.resolve(fileName).apply {
        ZipOutputStream(outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry(if (pluginYaml != null) "plugin.yml" else "other.txt"))
            zip.write((pluginYaml ?: "").toByteArray())
        }
    }

    @Test
    fun `other jars of the same plugin are deleted`() {
        val current = jar("shop-1.1.jar", "name: Shop\n")
        jar("shop-1.0.jar", "name: Shop\nversion: '1.0'\n")
        jar("shop-addon.jar", "name: ShopAddon\n")
        jar("library.jar", null)
        jar("broken.jar", "name: [")
        dir.resolve("no-zip.jar").writeText("mine")
        dir.resolve("shop.txt").writeText("mine")

        deleteOtherJars(current) { jar, e -> throw AssertionError(jar.path, e) }

        assertEquals(
            setOf("shop-1.1.jar", "shop-addon.jar", "library.jar", "broken.jar", "no-zip.jar", "shop.txt"),
            dir.list()!!.toSet()
        )
    }

    @Test
    fun `nothing is deleted if the jar isn't a plugin`() {
        val current = jar("shop-1.1.jar", null)
        jar("shop-1.0.jar", null)

        deleteOtherJars(current) { jar, e -> throw AssertionError(jar.path, e) }

        assertEquals(setOf("shop-1.0.jar", "shop-1.1.jar"), dir.list()!!.toSet())
    }

    @Test
    fun `eula is accepted only if the file says so`() {
        val file = dir.resolve("eula.txt")
        assertFalse(isEulaAccepted(file))
        // what the server writes
        file.writeText("#By changing the setting below to TRUE you are indicating your agreement to our EULA.\neula=false\n")
        assertFalse(isEulaAccepted(file))
        file.writeText("#Mon Dec 29\neula = TRUE \n")
        assertTrue(isEulaAccepted(file))
    }
}
