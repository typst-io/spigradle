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

import com.intellij.codeInsight.NullableNotNullManager
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.PsiClassType
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiModifier
import com.intellij.psi.PsiModifierListOwner
import com.intellij.psi.PsiType
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.util.ClassUtil
import com.intellij.psi.util.InheritanceUtil
import org.jetbrains.plugins.gradle.service.project.GradleProjectResolverUtil
import org.jetbrains.uast.UMethod
import org.jetbrains.uast.UParameter

/** A function returning a ChestView (or a PageViewLayout), and how to build and call it. */
data class ViewPreviewTarget(
    val module: Module,
    /** JVM binary name of the class that declares the method, e.g. `com.example.MenuKt` or `com.example.Menu$Companion`. */
    val className: String,
    val methodName: String,
    /** Tells overloads apart, e.g. `(Lorg/bukkit/entity/Player;I)Lio/typst/view/ChestView;`. */
    val descriptor: String?,
    val parameters: List<Parameter>,
    val displayName: String,
    val rootProjectPath: String,
    val gradleProjectPath: String,
    val sourceSetName: String,
    val pointer: SmartPsiElementPointer<PsiElement>,
) {
    /** What only the source tells about a parameter; the preview runner sees its type. */
    data class Parameter(val name: String, val nullable: Boolean, val defaultText: String?)

    /** Identifies the function when its edited arguments are stored. */
    val key: String get() = "$gradleProjectPath/$sourceSetName/$className#$methodName${descriptor.orEmpty()}"

    companion object {
        /** Whether the method can be previewed; cheap enough for the gutter. Must run in a read action. */
        fun isPreviewable(method: UMethod): Boolean {
            if (method.isConstructor) return false
            val psi = method.javaPsi
            if (psi.hasModifierProperty(PsiModifier.ABSTRACT)) return false
            val containing = psi.containingClass ?: return false
            if (containing.isInterface && !psi.hasModifierProperty(PsiModifier.STATIC) &&
                !psi.hasModifierProperty(PsiModifier.DEFAULT)
            ) return false
            if (containing.qualifiedName == null) return false
            return isViewType(method.returnType)
        }

        fun isViewType(type: PsiType?): Boolean {
            val resolved = (type as? PsiClassType)?.resolve() ?: return false
            return InheritanceUtil.isInheritor(resolved, ViewLibraryDetector.CHEST_VIEW) ||
                InheritanceUtil.isInheritor(resolved, ViewLibraryDetector.PAGE_VIEW_LAYOUT) ||
                resolved.qualifiedName == ViewLibraryDetector.CHEST_VIEW ||
                resolved.qualifiedName == ViewLibraryDetector.PAGE_VIEW_LAYOUT
        }

        /** Must run in a read action. Returns null with a reason when the method cannot be previewed. */
        fun create(method: UMethod): Result {
            if (!isPreviewable(method)) return Result.Failure("not a function returning a ChestView")
            val psi = method.javaPsi
            val containing = psi.containingClass ?: return Result.Failure("the function has no enclosing class")
            val className = ClassUtil.getJVMClassName(containing)
                ?: return Result.Failure("cannot find the JVM class of ${containing.name}")
            val source = method.sourcePsi ?: return Result.Failure("no source")
            val module = ModuleUtilCore.findModuleForPsiElement(source)
                ?: return Result.Failure("the file is not part of a module")
            val rootProjectPath = ExternalSystemApiUtil.getExternalRootProjectPath(module)
                ?: return Result.Failure("module ${module.name} is not imported from Gradle")
            val gradlePath = GradleProjectResolverUtil.getGradleIdentityPathOrNull(module)
                ?: return Result.Failure("module ${module.name} is not imported from Gradle")
            val sourceSet = GradleProjectResolverUtil.getSourceSetName(module) ?: "main"
            val parameters = parametersOf(method)
            val display = "${containing.name}.${psi.name}(${parameters.joinToString { it.name }})"
            val pointer = SmartPointerManager.createPointer(source)
            return Result.Success(
                ViewPreviewTarget(
                    module, className, psi.name, ClassUtil.getAsmMethodSignature(psi), parameters,
                    display, rootProjectPath, gradlePath, sourceSet, pointer,
                )
            )
        }

        /** Must run in a read action. */
        fun parametersOf(method: UMethod): List<Parameter> = method.uastParameters.map { parameter ->
            Parameter(
                name = parameter.name,
                nullable = isNullable(parameter),
                defaultText = parameter.uastInitializer?.sourcePsi?.text?.let { StringUtil.shortenTextWithEllipsis(it, MAX_DEFAULT_TEXT, 0) },
            )
        }

        private fun isNullable(parameter: UParameter): Boolean {
            // Kotlin's light classes carry no annotations for private functions, so read the type as it is written.
            val written = parameter.typeReference?.sourcePsi?.text?.trim()
            if (written != null && written.endsWith("?")) return "->" !in written || written.endsWith(")?")
            val psi = parameter.javaPsi as? PsiModifierListOwner ?: return false
            return NullableNotNullManager.isNullable(psi)
        }

        private const val MAX_DEFAULT_TEXT = 60
    }

    sealed interface Result {
        data class Success(val target: ViewPreviewTarget) : Result
        data class Failure(val reason: String) : Result
    }
}
