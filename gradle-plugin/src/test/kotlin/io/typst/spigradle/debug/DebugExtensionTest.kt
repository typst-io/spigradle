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

import io.typst.spigradle.paper.PaperPlugin
import io.typst.spigradle.spigot.SpigotPlugin
import org.gradle.testfixtures.ProjectBuilder
import kotlin.test.Test
import kotlin.test.assertEquals

class DebugExtensionTest {
    @Test
    fun `debugger can connect only from the same machine by default`() {
        for (plugin in listOf(SpigotPlugin::class.java, PaperPlugin::class.java)) {
            val project = ProjectBuilder.builder().build()
            project.pluginManager.apply("java")
            project.pluginManager.apply(plugin)
            val debug = project.extensions.getByType(DebugExtension::class.java)
            debug.jvmDebugPort.set(5006)

            assertEquals(
                listOf("-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=127.0.0.1:5006"),
                debug.jvmArgs.get(),
                plugin.simpleName
            )
        }
    }
}
