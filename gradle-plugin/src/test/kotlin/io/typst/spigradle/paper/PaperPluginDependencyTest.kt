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

package io.typst.spigradle.paper

import org.gradle.testfixtures.ProjectBuilder
import kotlin.test.Test
import kotlin.test.assertEquals

class PaperPluginDependencyTest {
    @Test
    fun `every server dependency is either a depend or a soft depend`() {
        val project = ProjectBuilder.builder().build()
        project.pluginManager.apply(PaperBasePlugin::class.java)
        val dependencies = project.extensions.getByType(PaperExtension::class.java).serverDependencies
        for (load in listOf("BEFORE", "AFTER")) {
            for (required in listOf(true, false)) {
                dependencies.register("$load-$required") {
                    this.load.set(load)
                    this.required.set(required)
                }
            }
        }

        // it's required and its load order doesn't matter by default
        dependencies.register("default")
        dependencies.register("BEFORE-default") { load.set("BEFORE") }

        val ctx = PaperPlugin.createPaperDebugRegistrationContext(project)

        assertEquals(setOf("BEFORE-true", "BEFORE-default"), ctx.depend.get())
        assertEquals(setOf("BEFORE-false", "AFTER-true", "AFTER-false", "default"), ctx.softDepend.get())
    }
}
