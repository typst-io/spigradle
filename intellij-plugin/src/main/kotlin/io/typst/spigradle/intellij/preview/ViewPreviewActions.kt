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

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.DumbAwareToggleAction
import io.typst.spigradle.intellij.settings.SpigradleConfigurable

private fun AnActionEvent.previewState(): ViewPreviewService.State? =
    project?.let { ViewPreviewService.getInstance(it).state.value }

class RerunViewPreviewAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = e.previewState()?.target != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        ViewPreviewService.getInstance(e.project ?: return).rerun()
    }
}

class StopViewPreviewAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = e.previewState()?.phase in ACTIVE
    }

    override fun actionPerformed(e: AnActionEvent) {
        ViewPreviewService.getInstance(e.project ?: return).stop()
    }

    private companion object {
        val ACTIVE = setOf(ViewPreviewService.Phase.BUILDING, ViewPreviewService.Phase.STARTING, ViewPreviewService.Phase.RUNNING)
    }
}

/** Opens the function's view again in the running preview, as after `ViewAction.Reopen`. */
class ReopenViewPreviewAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = e.previewState()?.phase == ViewPreviewService.Phase.RUNNING
    }

    override fun actionPerformed(e: AnActionEvent) {
        ViewPreviewService.getInstance(e.project ?: return).reopen()
    }
}

class ToggleViewPreviewAction : DumbAwareToggleAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun isSelected(e: AnActionEvent): Boolean = ViewPreviewSettings.getInstance().enabled

    override fun setSelected(e: AnActionEvent, state: Boolean) {
        ViewPreviewSettings.getInstance().enabled = state
        if (!state) e.project?.let { ViewPreviewService.getInstance(it).stop() }
    }
}

class OpenPreviewSettingsAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun actionPerformed(e: AnActionEvent) {
        ShowSettingsUtil.getInstance().showSettingsDialog(e.project, SpigradleConfigurable::class.java)
    }
}
