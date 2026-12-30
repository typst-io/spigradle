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

import com.intellij.ide.projectWizard.NewProjectWizard
import com.intellij.ide.projectWizard.ProjectTypeStep
import com.intellij.openapi.roots.ui.configuration.ModulesProvider
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.LightPlatformTestCase
import java.awt.Component
import java.awt.Container

/**
 * The New Project dialog takes the selected page's preferred height as its minimum height, so a tall page makes
 * the dialog taller than the screen. The Spigradle page must stay close to the built-in Java page.
 */
class NewProjectDialogSizeTest : LightPlatformTestCase() {
    fun `test spigradle page is not much taller than the java page`() {
        val wizard = NewProjectWizard(null, ModulesProvider.EMPTY_MODULES_PROVIDER, null)
        Disposer.register(testRootDisposable, wizard.disposable)
        val typeStep = wizard.sequence.allSteps.filterIsInstance<ProjectTypeStep>().first()

        val java = heightWith(typeStep, "Java")
        val spigradle = heightWith(typeStep, "Spigradle")
        println("New Project dialog minimum height: Java=$java, Spigradle=$spigradle")
        assertTrue("Spigradle page is $spigradle px tall, Java page is $java px", spigradle <= java + MAX_EXTRA)
    }

    private fun heightWith(step: ProjectTypeStep, group: String): Int {
        assertTrue(group, step.setSelectedTemplate(group, null))
        val root = step.component
        invalidateAll(root)
        return root.minimumSize.height
    }

    private fun invalidateAll(c: Component) {
        c.invalidate()
        if (c is Container) c.components.forEach(::invalidateAll)
    }

    private companion object {
        /**
         * About eight rows: room for the platform, versions, libraries and debug server the Java page does not
         * have. The page was 1254 px (Java 462 px) before its optional fields were collapsed.
         */
        const val MAX_EXTRA = 260
    }
}
