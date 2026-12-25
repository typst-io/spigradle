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

import io.typst.spigradle.writeGroovy
import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

class ClientGradleTest {
    @TempDir
    lateinit var dir: File

    @BeforeTest
    fun setup() {
        dir.resolve("settings.gradle").writeGroovy("rootProject.name = 'main'")
        dir.resolve("build.gradle").writeGroovy(
            """
            plugins {
                id 'java'
                id 'io.typst.spigradle.spigot'
            }
            spigot {
                main = 'demo.Main'
            }
            debugSpigot {
                version.set('26.1.2')
                eula.set(true)
                client {
                    hidden = true
                    jvmArgs.add('-Xmx3G')
                    // Java 25 may not be installed
                    javaHome = debugSpigot.javaHome
                }
            }
            def client = debugSpigot.client
            tasks.register('printClient') {
                def values = provider {
                    [client.version, client.hidden, client.jvmArgs].collect { it.get() }.join(' ')
                }
                doLast { println(values.get()) }
            }
            // replace what needs the network, the real server or the real game
            ['downloadClient', 'downloadPaper', 'preparePluginDependencies', 'debugMain', 'runClient'].each { name ->
                tasks.named(name) {
                    actions = []
                    doLast { println("ran " + name) }
                }
            }
            tasks.named('runClient') {
                doLast { println("hidden=" + it.hidden.get()) }
            }
            def launch = file('launch.json')
            tasks.named('downloadClient') {
                launchFile.set(launch)
                doLast { launch.text = '{}' }
            }
            """.trimIndent()
        )
    }

    private fun build(vararg tasks: String): BuildResult = GradleRunner.create()
        .withProjectDir(dir)
        .withPluginClasspath()
        .withArguments(*tasks, "--configuration-cache", "--stacktrace")
        .withGradleVersion("9.0.0")
        .build()
        .also { println(it.output) }

    @Test
    fun `client is configured in the debug extension`() {
        assertContains(build("printClient", "-q").output, "26.1.2 true [-Xmx3G]")
    }

    @Test
    fun `only the client is run`() {
        val first = build("runClient", "--no-hidden")
        assertContains(first.output, "Configuration cache entry stored.")
        assertEquals(listOf(":downloadClient", ":runClient"), first.tasks.map { it.path })
        // the option wins over the extension
        assertContains(first.output, "hidden=false")
        assertContains(build("runClient", "--no-hidden").output, "Reusing configuration cache.")
    }
}
