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

package io.typst.spigradle.release

import com.sun.net.httpserver.HttpServer
import io.typst.spigradle.catalog.SpigradleCatalogPublishPlugin
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * Publishes a catalog to a folder, while a fake server tells what Maven Central and the Gradle Plugin Portal have.
 */
class CatalogReleaseGradleTest {
    @TempDir
    lateinit var dir: File

    // the path to the content, or to the status if it's a number
    private val files = ConcurrentHashMap<String, String>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)

    @BeforeTest
    fun setup() {
        server.createContext("/") { exchange ->
            exchange.use {
                val content = files[it.requestURI.path.trimStart('/')] ?: "404"
                val status = content.toIntOrNull()
                val body = if (status == null) content.toByteArray() else ByteArray(0)
                it.sendResponseHeaders(status ?: 200, if (body.isEmpty()) -1 else body.size.toLong())
                if (body.isNotEmpty()) it.responseBody.write(body)
            }
        }
        server.start()
        val classpath = File(SpigradleCatalogPublishPlugin::class.java.protectionDomain.codeSource.location.toURI())
        dir.resolve("catalog-classpath.txt").writeText(classpath.absolutePath)
        dir.resolve("settings.gradle").writeText("rootProject.name = 'paper-catalog'")
        dir.resolve("build.gradle").writeText(
            """
            import io.typst.spigradle.catalog.PluginDependency
            import io.typst.spigradle.catalog.Version

            buildscript { dependencies { classpath files(file('catalog-classpath.txt').text) } }
            apply plugin: io.typst.spigradle.catalog.SpigradleCatalogPublishPlugin

            group = 'io.typst'
            version = property('catalog.paper.version')
            def spigradle = new Version(property('spigradle.version'), 'spigradle')
            spigradleCatalog {
                versions.set([spigradle])
                plugins.set([new PluginDependency('io.typst.spigradle.paper', spigradle, 'paper')])
                libraries.set([])
            }
            publishing {
                publications { catalog(MavenPublication) { from components.versionCatalog } }
                repositories { maven { name = 'remote'; url = file('remote') } }
            }
            """.trimIndent()
        )
        writeProperties("5.0.0", "1.0.0")
    }

    @AfterTest
    fun stop() = server.stop(0)

    private val propertiesFile: File get() = dir.resolve("gradle.properties")

    private fun writeProperties(spigradle: String, catalog: String) =
        propertiesFile.writeText("# keep\r\nspigradle.version=$spigradle\r\ncatalog.paper.version=$catalog\r\nother=1")

    private fun runner(task: String): GradleRunner {
        val address = "http://127.0.0.1:${server.address.port}"
        return GradleRunner.create().withProjectDir(dir)
            .withArguments(task, "-Pcatalog.repository=$address/central", "-Pplugin.repository=$address/portal", "--stacktrace")
    }

    private fun publishCatalog(version: String, spigradle: String, isListed: Boolean = true) {
        if (isListed) {
            files["central/io/typst/paper-catalog/maven-metadata.xml"] =
                "<versions><version>0.9.0</version><version>$version</version><version>9.0.0-beta</version></versions>"
        }
        files["central/io/typst/paper-catalog/$version/paper-catalog-$version.toml"] = """
            [versions]
            spigradle = "$spigradle"
            [plugins]
            paper = {id = "io.typst.spigradle.paper", version.ref = "spigradle" }
        """.trimIndent()
    }

    private fun publishPlugin(version: String) {
        files["portal/io/typst/spigradle/paper/io.typst.spigradle.paper.gradle.plugin/$version/io.typst.spigradle.paper.gradle.plugin-$version.pom"] = "<project/>"
    }

    private fun isUploaded(version: String): Boolean =
        dir.resolve("remote/io/typst/paper-catalog/$version/paper-catalog-$version.toml").isFile

    @Test
    fun `updates the version, and only that`() {
        publishCatalog("1.0.0", "5.0.0")
        writeProperties("5.1.0", "1.0.0")

        assertContains(runner("updateCatalogVersion").build().output, "catalog.paper.version: 1.0.0 -> 1.1.0")
        val expected = "# keep\r\nspigradle.version=5.1.0\r\ncatalog.paper.version=1.1.0\r\nother=1"
        assertEquals(expected, propertiesFile.readText())

        // it isn't raised again until that is published
        assertContains(runner("updateCatalogVersion").build().output, "catalog.paper.version stays 1.1.0")
        assertEquals(expected, propertiesFile.readText())
    }

    @Test
    fun `changes nothing if it can't tell what is published`() {
        files["central/io/typst/paper-catalog/maven-metadata.xml"] = "503"
        val before = propertiesFile.readText()

        assertContains(runner("updateCatalogVersion").buildAndFail().output, "answered with 503")
        assertEquals(before, propertiesFile.readText())
        assertContains(runner("publishCatalog").buildAndFail().output, "answered with 503")
        assertFalse(isUploaded("1.0.0"))
    }

    @Test
    fun `publishes a new catalog once its plugins can be downloaded`() {
        val failure = runner("publishCatalog").buildAndFail()
        assertContains(failure.output, "nobody can get io.typst.spigradle.paper 5.0.0 yet")
        assertFalse(isUploaded("1.0.0"))

        publishPlugin("5.0.0")
        runner("publishCatalog").build()
        assertEquals(true, isUploaded("1.0.0"))
    }

    @Test
    fun `refuses to publish a forgotten version`() {
        publishCatalog("1.0.0", "5.0.0")
        publishPlugin("5.0.1")
        writeProperties("5.0.1", "1.0.0")

        // `publish` is no way around it
        for (task in listOf("publishCatalog", "publish")) {
            val output = runner(task).buildAndFail().output
            assertContains(output, "paper-catalog 1.0.0 can't be published")
            assertContains(output, "so it has to be 1.0.1")
        }
        assertFalse(isUploaded("1.0.0"))
    }

    @Test
    fun `skips a catalog that hasn't changed`() {
        publishCatalog("1.0.0", "5.0.0")

        val result = runner("publishCatalog").build()

        assertEquals(TaskOutcome.SKIPPED, result.task(":publishCatalogPublicationToRemoteRepository")?.outcome)
        assertFalse(isUploaded("1.0.0"))
    }

    // the list of versions on Maven Central is updated later than the files
    @Test
    fun `knows a version that isn't listed yet`() {
        publishCatalog("1.0.0", "5.0.0")
        publishCatalog("1.0.1", "5.0.1", isListed = false)
        writeProperties("5.0.2", "1.0.1")

        assertContains(runner("updateCatalogVersion").build().output, "catalog.paper.version: 1.0.1 -> 1.0.2")
    }
}
