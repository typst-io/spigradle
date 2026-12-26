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

package io.typst.spigradle.intellij.settings

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.options.BoundConfigurable
import com.intellij.openapi.ui.DialogPanel
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.bindIntValue
import com.intellij.ui.dsl.builder.bindSelected
import com.intellij.ui.dsl.builder.bindText
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.layout.selected
import io.typst.spigradle.intellij.SpigradleBundle.message
import io.typst.spigradle.intellij.preview.ViewPreviewSettings
import io.typst.spigradle.intellij.preview.render.MinecraftAssetService
import io.typst.spigradle.intellij.versions.SpigradleVersionService

class SpigradleConfigurable : BoundConfigurable(message("settings.display.name")) {
    private val settings = ViewPreviewSettings.getInstance()

    override fun createPanel(): DialogPanel = panel {
        group(message("settings.preview.group")) {
            lateinit var enabled: com.intellij.ui.dsl.builder.Cell<javax.swing.JCheckBox>
            row {
                enabled = checkBox(message("settings.preview.enabled"))
                    .bindSelected(settings.state::enabled)
                    .comment(message("settings.preview.enabled.comment"))
            }
            indent {
                lateinit var textures: com.intellij.ui.dsl.builder.Cell<javax.swing.JCheckBox>
                row {
                    textures = checkBox(message("settings.preview.textures"))
                        .bindSelected(settings.state::downloadTextures)
                        .comment(message("settings.preview.textures.comment"))
                }
                row(message("settings.preview.texture.version")) {
                    textField()
                        .bindText({ settings.state.textureVersion.orEmpty() }, { settings.state.textureVersion = it.trim() })
                        .comment(message("settings.preview.texture.version.comment"))
                }.enabledIf(textures.component.selected)
                row(message("settings.preview.scale")) {
                    spinner(1..8).bindIntValue(settings.state::scale)
                }
                row(message("settings.preview.mockbukkit")) {
                    textField()
                        .align(AlignX.FILL)
                        .bindText({ settings.state.mockBukkitOverride.orEmpty() }, { settings.state.mockBukkitOverride = it.trim() })
                        .comment(message("settings.preview.mockbukkit.comment"))
                }
                row {
                    lateinit var result: com.intellij.ui.dsl.builder.Cell<javax.swing.JLabel>
                    button(message("settings.preview.clear.cache")) {
                        ApplicationManager.getApplication().executeOnPooledThread {
                            MinecraftAssetService.getInstance().clearCache()
                            ApplicationManager.getApplication().invokeLater(
                                { result.component.text = message("settings.preview.cache.cleared") },
                                com.intellij.openapi.application.ModalityState.any(),
                            )
                        }
                    }
                    result = label("")
                }
            }.enabledIf(enabled.component.selected)
        }
        group(message("settings.versions.group")) {
            row {
                lateinit var result: com.intellij.ui.dsl.builder.Cell<javax.swing.JLabel>
                button(message("settings.versions.refresh")) {
                    SpigradleVersionService.getInstance().invalidate()
                    result.component.text = message("settings.versions.refreshed")
                }.comment(message("settings.versions.comment"))
                result = label("")
            }
        }
    }

    override fun apply() {
        super.apply()
        settings.fireChanged()
    }
}
