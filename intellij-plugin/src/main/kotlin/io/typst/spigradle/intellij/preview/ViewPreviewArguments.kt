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

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.SerializablePersistentStateComponent
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project

/** Argument values the user entered in the preview, by function and argument path. Kept in the workspace file. */
@Service(Service.Level.PROJECT)
@State(name = "SpigradleViewPreviewArguments", storages = [Storage(StoragePathMacros.WORKSPACE_FILE)])
class ViewPreviewArguments : SerializablePersistentStateComponent<ViewPreviewArguments.Edits>(Edits()) {
    data class Edits(@JvmField val functions: Map<String, Map<String, String>> = emptyMap())

    fun get(function: String): Map<String, String> = state.functions[function].orEmpty()

    fun set(function: String, edits: Map<String, String>) {
        if (get(function) == edits) return
        updateState { state -> Edits(if (edits.isEmpty()) state.functions - function else state.functions + (function to edits)) }
    }

    companion object {
        fun getInstance(project: Project): ViewPreviewArguments = project.service()
    }
}
