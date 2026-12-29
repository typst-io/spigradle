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

import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class GamesTest {
    @TempDir
    lateinit var dir: File

    @Test
    fun `server is restarted if the plugins that the user has put into it change`() {
        assertEquals(emptyList(), Games.describeJars(dir.resolve("plugins")))

        val vault = dir.resolve("plugins/Vault.jar").apply { parentFile.mkdirs() }
        vault.writeText("1.7")
        val before = Games.describeJars(vault.parentFile)
        // what the plugins write themselves
        dir.resolve("plugins/Vault/config.yml").apply { parentFile.mkdirs() }.writeText("")
        dir.resolve("plugins/.paper-remapped").mkdirs()
        assertEquals(before, Games.describeJars(vault.parentFile))

        vault.writeText("1.7.3")
        val updated = Games.describeJars(vault.parentFile)
        assertNotEquals(before, updated)
        dir.resolve("plugins/LuckPerms.jar").writeText("5.5")
        assertNotEquals(updated, Games.describeJars(vault.parentFile))
    }
}
