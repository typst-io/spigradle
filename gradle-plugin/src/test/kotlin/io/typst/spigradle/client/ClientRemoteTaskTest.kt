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

import io.typst.spigradle.core.client.ClientInstaller
import org.gradle.api.GradleException
import org.gradle.testfixtures.ProjectBuilder
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ClientRemoteTaskTest {
    @Test
    fun `versions since 26_1 are supported`() {
        val versions = listOf(
            "latest", "", "1.8", "1.21.8", "1.21.11", "25w14a", "26.1-rc-1", "26.1", "26.1.2", "26.4-rc-2", "26.10", "27.1"
        )
        assertEquals(
            listOf("26.1", "26.1.2", "26.4-rc-2", "26.10", "27.1"),
            versions.filter { ClientInstaller.isSupported(it) }
        )
    }

    @Test
    fun `tells which version is needed before anything is downloaded`() {
        val task = ProjectBuilder.builder().build().tasks.register("downloadClient", ClientDownloadTask::class.java).get()
        task.version.set("1.21.8")
        val message = assertFailsWith<GradleException> { task.download() }.message.orEmpty()
        assertContains(message, "Minecraft 26.1 or higher, but its version is 1.21.8")
        assertContains(message, "debugSpigot.client.version")
    }
}
