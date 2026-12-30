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

package io.typst.spigradle.bungee

import org.gradle.testfixtures.ProjectBuilder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class BungeeExtensionTest {
    private fun extension(): BungeeExtension {
        val project = ProjectBuilder.builder().build()
        project.pluginManager.apply(BungeeBasePlugin::class.java)
        return project.extensions.getByType(BungeeExtension::class.java)
    }

    // the keys have to match the fields of net.md_5.bungee.api.plugin.PluginDescription
    @Test
    fun `writes dependencies with the keys BungeeCord reads`() {
        val map = extension().apply {
            depend.set(listOf("Foo"))
            softDepend.set(listOf("Bar"))
        }.toMap()

        assertEquals(listOf("Foo"), map["depends"])
        assertEquals(listOf("Bar"), map["softDepends"])
        assertFalse("depend" in map)
        assertFalse("softdepend" in map)
    }

    @Test
    fun `omits empty dependencies`() {
        val map = extension().toMap()

        assertFalse("depends" in map)
        assertFalse("softDepends" in map)
    }
}
