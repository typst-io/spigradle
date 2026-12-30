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

import com.intellij.ide.util.projectWizard.WizardContext
import com.intellij.ide.wizard.GitNewProjectWizardStep
import com.intellij.ide.wizard.NewProjectWizardBaseStep
import com.intellij.ide.wizard.RootNewProjectWizardStep
import com.intellij.testFramework.LightPlatformTestCase
import com.intellij.ui.dsl.builder.panel
import io.typst.spigradle.intellij.wizard.Language
import io.typst.spigradle.intellij.wizard.Platform
import io.typst.spigradle.intellij.wizard.SpigradleAssetsStep
import io.typst.spigradle.intellij.wizard.SpigradleProjectTemplate
import io.typst.spigradle.intellij.wizard.SpigradleStep

/** Builds the wizard UI and resolves a project model for every platform, as the New Project dialog would. */
class SpigradleWizardTest : LightPlatformTestCase() {
    fun `test wizard resolves a model for every platform`() {
        val context = WizardContext(null, testRootDisposable)
        val root = RootNewProjectWizardStep(context)
        val base = NewProjectWizardBaseStep(root)
        val git = GitNewProjectWizardStep(base)
        val step = SpigradleStep(git)
        SpigradleAssetsStep(step)
        panel {
            root.setupUI(this)
            base.setupUI(this)
            git.setupUI(this)
            step.setupUI(this)
        }
        base.name = "demo-plugin"
        base.path = java.nio.file.Files.createTempDirectory("spigradle-wizard").toString()

        for (platform in Platform.entries) {
            for (language in Language.entries) {
                step.platformProperty.set(platform)
                step.languageProperty.set(language)
                val model = step.createModel()
                assertEquals(platform, model.platform)
                assertEquals(language, model.language)
                assertTrue(model.toString(), model.platformVersion.isNotBlank())
                assertTrue(model.toString(), model.spigradleVersion.isNotBlank())
                assertTrue(model.toString(), model.mainClass.endsWith("DemoPlugin"))
                if (platform == Platform.PAPER) assertNotNull(model.paperApi)
                val files = SpigradleProjectTemplate.render(model)
                assertTrue(files.keys.toString(), "build.gradle.kts" in files && "settings.gradle.kts" in files)
            }
        }
    }
}
