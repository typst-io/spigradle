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

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.BaseState
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.SimplePersistentStateComponent
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.util.messages.Topic

@Service(Service.Level.APP)
@State(name = "SpigradleViewPreview", storages = [Storage("spigradle.xml")])
class ViewPreviewSettings : SimplePersistentStateComponent<ViewPreviewSettings.Options>(Options()) {

    class Options : BaseState() {
        /** Gutter icons and the Bukkit View tool window. */
        var enabled by property(true)

        /** Item textures come from the official Minecraft client jar, downloaded once per version into the IDE cache. */
        var downloadTextures by property(true)

        /** Minecraft version of the textures; empty uses the project's Paper/Spigot API version. */
        var textureVersion by string("")

        /** Size of one GUI pixel. */
        var scale by property(3)

        /** Replaces the MockBukkit dependency chosen from the API version, as `group:artifact:version`. */
        var mockBukkitOverride by string("")
    }

    var enabled: Boolean
        get() = state.enabled
        set(value) {
            if (state.enabled == value) return
            state.enabled = value
            ApplicationManager.getApplication().messageBus.syncPublisher(TOPIC).settingsChanged()
        }

    fun fireChanged() {
        ApplicationManager.getApplication().messageBus.syncPublisher(TOPIC).settingsChanged()
    }

    fun interface Listener {
        fun settingsChanged()
    }

    companion object {
        @JvmField
        val TOPIC: Topic<Listener> = Topic.create("Spigradle view preview settings", Listener::class.java)

        fun getInstance(): ViewPreviewSettings = ApplicationManager.getApplication().service()
    }
}
