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

package io.typst.spigradle.spigot

import org.gradle.api.plugins.ExtensionAware
import org.gradle.testfixtures.ProjectBuilder
import java.net.URI
import kotlin.test.Test
import kotlin.test.assertEquals

class PaperRepositoryExtensionTest {
    @Test
    fun `purpurmc adds the Purpur repository`() {
        val project = ProjectBuilder.builder().build()
        project.pluginManager.apply(SpigotBasePlugin::class.java)
        val repositories = (project.repositories as ExtensionAware).extensions
            .getByType(PaperRepositoryExtension::class.java)

        assertEquals(URI(PaperRepositories.PURPUR_MC.address), repositories.purpurmc().url)
    }
}
