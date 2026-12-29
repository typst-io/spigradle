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

package io.typst.spigradle.core.client

import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

class ClientGameDirTest {
    @TempDir
    lateinit var dir: File

    @Test
    fun `settings changed in the game are kept`() {
        ClientGameDir(dir).prepare()
        val options = dir.resolve("options.txt")
        assertContains(options.readText(), "pauseOnLostFocus:false")

        options.writeText("fov:0.5\n")
        ClientGameDir(dir).prepare()
        assertEquals("fov:0.5\n", options.readText())
    }
}
