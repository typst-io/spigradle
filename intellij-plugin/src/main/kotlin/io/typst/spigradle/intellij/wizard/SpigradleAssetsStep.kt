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

import com.intellij.openapi.project.Project
import org.jetbrains.plugins.gradle.service.project.wizard.GradleAssetsNewProjectWizardStep
import org.jetbrains.plugins.gradle.service.project.wizard.addGradleWrapperAsset

/** Writes the generated files; the parent Gradle step then links and imports the project. */
class SpigradleAssetsStep(parent: SpigradleStep) : GradleAssetsNewProjectWizardStep<SpigradleStep>(parent) {
    override fun setupAssets(project: Project) {
        val model = parent.createModel()
        if (context.isCreatingNewProject) {
            addGradleWrapperAsset(parent.gradleVersionToUse)
        }
        for ((path, content) in SpigradleProjectTemplate.render(model)) {
            if (path == ".gitignore" && !context.isCreatingNewProject) continue
            addFileAsset(path, content)
        }
        addEmptyDirectoryAsset("src/main/resources")
        addEmptyDirectoryAsset("src/test/${model.language.sourceDir}")
        addFilesToOpen(SpigradleProjectTemplate.mainClassPath(model))
    }
}
