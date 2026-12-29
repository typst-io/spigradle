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
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ConfigTest {
    @TempDir
    lateinit var dir: File

    private fun read(text: String): Config {
        dir.resolve("scenario.properties").writeText(text)
        return Config.read(dir)
    }

    @Test
    fun `everything has a default`() {
        assertEquals(Config(emptyList(), "26.1.2", isHidden = true), Config.read(dir))
        assertEquals(Config(), read(""))
    }

    @Test
    fun `values are read`() {
        assertEquals(
            Config(listOf("build/libs/Shop.jar", "../Vault.jar"), "26.2", isHidden = false),
            read("plugin = build\\libs\\Shop.jar, ../Vault.jar\nversion=26.2 \nhidden=false\n")
        )
    }

    @Test
    fun `mistakes are told instead of ignored`() {
        fun failure(text: String) = assertFailsWith<SetupException> { read(text) }.message.orEmpty()
        assertContains(failure("plugins=a.jar"), "Unknown property 'plugins'")
        assertContains(failure("hidden=yes"), "'hidden' in scenario.properties has to be true or false, but is 'yes'")
        assertContains(failure("version=1.21.8"), "Minecraft 26.1 or higher is needed")
    }
}
