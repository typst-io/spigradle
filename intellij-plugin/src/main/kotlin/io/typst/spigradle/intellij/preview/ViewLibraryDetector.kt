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

package io.typst.spigradle.intellij.preview

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.roots.ModuleRootEvent
import com.intellij.openapi.roots.ModuleRootListener
import com.intellij.openapi.roots.ProjectRootModificationTracker
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.PsiModificationTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Knows whether the project depends on typst-io/view, which turns the preview on. */
@Service(Service.Level.PROJECT)
class ViewLibraryDetector(private val project: Project, private val scope: CoroutineScope) {

    /** Must run in a read action; false while indexing. */
    fun isPresent(): Boolean {
        if (DumbService.isDumb(project)) return false
        return CachedValuesManager.getManager(project).getCachedValue(project) {
            val found = JavaPsiFacade.getInstance(project)
                .findClass(CHEST_VIEW, GlobalSearchScope.allScope(project)) != null
            // Libraries change the roots; a copy of the classes in the sources only changes the PSI.
            CachedValueProvider.Result.create(
                found, ProjectRootModificationTracker.getInstance(project), PsiModificationTracker.getInstance(project),
            )
        }
    }

    fun isPresentIn(module: Module): Boolean {
        if (DumbService.isDumb(project)) return false
        val scope = GlobalSearchScope.moduleWithDependenciesAndLibrariesScope(module, true)
        return JavaPsiFacade.getInstance(project).findClass(CHEST_VIEW, scope) != null
    }

    /** Shows the tool window only for projects that use the library and refreshes the gutter icons. */
    fun refresh() {
        scope.launch {
            DumbService.getInstance(project).waitForSmartMode()
            val present = readAction { isPresent() }
            withContext(Dispatchers.EDT) {
                if (project.isDisposed) return@withContext
                ToolWindowManager.getInstance(project).getToolWindow(ViewPreviewToolWindowFactory.ID)?.isAvailable = present
                DaemonCodeAnalyzer.getInstance(project).restart("typst-io/view availability changed")
            }
        }
    }

    companion object {
        const val CHEST_VIEW = "io.typst.view.ChestView"
        const val PAGE_VIEW_LAYOUT = "io.typst.view.page.PageViewLayout"

        fun getInstance(project: Project): ViewLibraryDetector = project.service()
    }
}

class ViewLibraryStartupActivity : ProjectActivity {
    override suspend fun execute(project: Project) {
        val detector = ViewLibraryDetector.getInstance(project)
        val parentDisposable = ViewPreviewService.getInstance(project)
        project.messageBus.connect(parentDisposable).subscribe(ModuleRootListener.TOPIC, object : ModuleRootListener {
            override fun rootsChanged(event: ModuleRootEvent) = detector.refresh()
        })
        ApplicationManager.getApplication().messageBus.connect(parentDisposable)
            .subscribe(ViewPreviewSettings.TOPIC, ViewPreviewSettings.Listener { detector.refresh() })
        detector.refresh()
    }
}
