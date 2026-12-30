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

import com.intellij.codeInsight.daemon.LineMarkerInfo
import com.intellij.codeInsight.daemon.LineMarkerProviderDescriptor
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiNameIdentifierOwner
import io.typst.spigradle.intellij.SpigradleBundle
import io.typst.spigradle.intellij.SpigradleIcons
import org.jetbrains.uast.UMethod
import org.jetbrains.uast.getUParentForIdentifier
import javax.swing.Icon

/** "Preview bukkit-view" next to every function that returns a ChestView. */
class ViewPreviewLineMarkerProvider : LineMarkerProviderDescriptor() {
    override fun getName(): String = SpigradleBundle.message("preview.gutter.name")

    override fun getIcon(): Icon = SpigradleIcons.ChestView

    override fun getLineMarkerInfo(element: PsiElement): LineMarkerInfo<*>? {
        if (element.firstChild != null) return null // identifiers are leaves
        val owner = element.parent as? PsiNameIdentifierOwner ?: return null
        if (owner.nameIdentifier != element) return null
        if (!ViewPreviewSettings.getInstance().enabled) return null
        if (!ViewLibraryDetector.getInstance(element.project).isPresent()) return null
        val method = getUParentForIdentifier(element) as? UMethod ?: return null
        if (!ViewPreviewTarget.isPreviewable(method)) return null

        return LineMarkerInfo(
            element,
            element.textRange,
            SpigradleIcons.ChestView,
            { SpigradleBundle.message("preview.gutter.tooltip") },
            { _, target -> ViewPreviewService.getInstance(target.project).previewAt(target) },
            GutterIconRenderer.Alignment.LEFT,
            { SpigradleBundle.message("preview.gutter.tooltip") },
        )
    }
}
