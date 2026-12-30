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
    private val project = ProjectBuilder.builder().build().also {
        it.pluginManager.apply(PaperBasePlugin::class.java)
    }
    private val extension = project.extensions.getByType(PaperExtension::class.java)

    @Test
    fun `debug server needs the required ones, whatever their load order is`() {
        for (load in listOf("BEFORE", "AFTER")) {
            for (required in listOf(true, false)) {
                extension.serverDependencies.register("$load-$required") {
                    this.load.set(load)
                    this.required.set(required)
                }
            }
        }
        // it's required and its load order doesn't matter by default
        extension.serverDependencies.register("default")
        extension.depend.set(listOf("Vault"))
        extension.softDepend.set(listOf("Optional", "default"))
        // the server doesn't need it
        extension.loadBefore.set(listOf("Later"))

        val ctx = PaperPlugin.createPaperDebugRegistrationContext(project)

        assertEquals(setOf("Vault", "BEFORE-true", "AFTER-true", "default"), ctx.depend.get())
        assertEquals(setOf("Optional", "BEFORE-false", "AFTER-false"), ctx.softDepend.get())
    }

    @Test
    fun `dependencies of plugin yml are written into paper-plugin yml too`() {
        extension.depend.set(listOf("Vault", "WorldEdit"))
        extension.softDepend.set(listOf("Optional"))
        extension.loadBefore.set(listOf("Later"))
        extension.serverDependencies.register("WorldEdit") { joinClasspath.set(false) }
        extension.serverDependencies.register("Other") { required.set(false) }
        extension.bootstrapDependencies.register("Early")

        assertEquals(
            mapOf(
                "bootstrap" to mapOf("Early" to emptyMap()),
                "server" to mapOf(
                    "Later" to mapOf("load" to "AFTER", "required" to false, "join-classpath" to false),
                    "Optional" to mapOf("load" to "BEFORE", "required" to false),
                    "Vault" to mapOf("load" to "BEFORE", "required" to true),
                    "WorldEdit" to mapOf("load" to "BEFORE", "required" to true, "join-classpath" to false),
                    "Other" to mapOf("required" to false),
                ),
            ),
            extension.toPaperPluginMap()["dependencies"]
        )
    }
}
