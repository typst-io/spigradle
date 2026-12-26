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

package io.typst.spigradle.intellij.wizard

import com.intellij.ide.util.projectWizard.WizardContext
import com.intellij.ide.wizard.GeneratorNewProjectWizard
import com.intellij.ide.wizard.GitNewProjectWizardStep
import com.intellij.ide.wizard.NewProjectWizardBaseStep
import com.intellij.ide.wizard.NewProjectWizardChainStep.Companion.nextStep
import com.intellij.ide.wizard.NewProjectWizardStep
import com.intellij.ide.wizard.RootNewProjectWizardStep
import io.typst.spigradle.intellij.SpigradleBundle
import io.typst.spigradle.intellij.SpigradleIcons
import javax.swing.Icon

/**
 * "Spigradle" in the New Project dialog: a Gradle project for a Paper, BungeeCord or NukkitX plugin.
 */
class SpigradleNewProjectWizard : GeneratorNewProjectWizard {
    override val id: String = "io.typst.spigradle"
    override val name: String = SpigradleBundle.message("wizard.name")
    override val icon: Icon = SpigradleIcons.Spigradle
    override val description: String = SpigradleBundle.message("wizard.generator.description")

    override fun createStep(context: WizardContext): NewProjectWizardStep =
        RootNewProjectWizardStep(context)
            .nextStep(::NewProjectWizardBaseStep)
            .nextStep(::GitNewProjectWizardStep)
            .nextStep(::SpigradleStep)
            .nextStep(::SpigradleAssetsStep)
}
