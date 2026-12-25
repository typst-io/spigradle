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

package io.typst.spigradle.client

import java.io.File

/**
 * Prepares the files of the game directory, without touching what the user changed in the game.
 */
internal class ClientGameDir(private val dir: File) {
    fun prepare() {
        dir.mkdirs()
        val file = dir.resolve("options.txt")
        if (file.exists()) return
        file.writeText(
            listOf(
                // the game would pause whenever its window isn't focused, which is always the case if it's hidden
                "pauseOnLostFocus:false",
                // skip the screens and hints of the first launch
                "onboardAccessibility:false",
                "skipMultiplayerWarning:true",
                "joinedFirstServer:true",
                "tutorialStep:none",
            ).joinToString("\n", postfix = "\n")
        )
    }
}
