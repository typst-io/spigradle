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

package io.typst.spigradle.catalog

import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/**
 * Reads what is published in a Maven repository. Only the answer 404 means that something isn't there: with any other
 * problem, e.g. without a network, it throws instead of taking a published catalog for a new one.
 */
class MavenRepositoryReader(address: String) {
    private val address: String = address.trimEnd('/')
    private val client: HttpClient = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(10)).build()

    /**
     * @param current the version in `gradle.properties`. It may be published already, though the list of versions, which
     * is updated later, doesn't have it yet
     * @return null if no release is published
     */
    fun findCatalog(group: String, artifact: String, current: String): PublishedCatalog? {
        val folder = "${group.replace('.', '/')}/$artifact"
        val listed = read("$folder/maven-metadata.xml")
            ?.let { xml -> VERSION.findAll(xml).mapNotNull { ReleaseVersion.parse(it.groupValues[1]) }.toList() }
            .orEmpty().maxOrNull()
        val candidate = ReleaseVersion.parse(current)?.takeIf { listed == null || it > listed }
        fun readCatalog(version: ReleaseVersion) = read("$folder/$version/$artifact-$version.toml")
            ?.let { PublishedCatalog(version, CatalogContent.parse(it)) }
        return candidate?.let { readCatalog(it) } ?: listed?.let {
            readCatalog(it) ?: throw IOException("$address lists $artifact $it, but doesn't have its file")
        }
    }

    /**
     * Whether Gradle finds the plugin here.
     */
    fun hasPlugin(id: String, version: String): Boolean =
        read("${id.replace('.', '/')}/$id.gradle.plugin/$version/$id.gradle.plugin-$version.pom") != null

    /**
     * @return null if it isn't there
     */
    private fun read(path: String): String? {
        val uri = URI("$address/$path")
        val request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(30)).build()
        val response = client.send(request, HttpResponse.BodyHandlers.ofString())
        return when (response.statusCode()) {
            200 -> response.body()
            404 -> null
            else -> throw IOException("$uri answered with ${response.statusCode()}")
        }
    }

    private companion object {
        val VERSION = Regex("<version>([^<]+)</version>")
    }
}
