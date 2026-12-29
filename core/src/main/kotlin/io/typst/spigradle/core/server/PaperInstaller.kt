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

package io.typst.spigradle.core.server

import io.typst.spigradle.core.InstallLog
import io.typst.spigradle.core.RemoteFile
import io.typst.spigradle.core.YamlValue
import io.typst.spigradle.core.encodePathSegment
import io.typst.spigradle.core.fetchHttpGetAsString
import io.typst.spigradle.core.retryHttp
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path

/**
 * Downloads the latest build of Paper for a [version] of Minecraft, regardless of its channel (ALPHA, BETA, STABLE).
 */
class PaperInstaller(private val version: String, private val log: InstallLog) {
    /**
     * Downloads the server to [target], unless it's already there. It keeps an older build if the API can't be reached.
     *
     * @return whether it's downloaded
     * @throws IllegalStateException if the API response doesn't match the expected schema
     */
    fun install(target: Path): Boolean {
        val build = try {
            val buildJsonURI = URI("https://fill.papermc.io/v3/projects/paper/versions/${encodePathSegment(version)}/builds")
            // the cached jar is good enough if the network is slow
            val attempts = if (Files.isRegularFile(target)) 1 else 3
            val buildsJson = retryHttp(buildJsonURI, attempts) { fetchHttpGetAsString(buildJsonURI).body() }
            findLatestBuild(buildsJson, version, target)
        } catch (e: Exception) {
            if (!Files.isRegularFile(target)) throw e
            log.warn("Couldn't check the latest build of Paper $version, using the cached jar: ${e.message}")
            return false
        }
        if (build.file.isDownloaded()) {
            log.debug("Paper $version build #${build.id} is up to date")
            return false
        }
        log.progress("Downloading Paper $version build #${build.id}")
        build.file.download()
        return true
    }

    companion object {
        internal fun findLatestBuild(buildsJson: String, version: String, target: Path): PaperBuild {
            val builds = YamlValue.parseJson(buildsJson).asList()?.mapNotNull { it.asMap() }
                ?: throw IllegalStateException("Unknown json schema: $buildsJson")
            val latest = builds.maxByOrNull {
                (it["id"]?.value as? Number)?.toInt() ?: -1
            } ?: throw IllegalStateException("No build of Paper $version")
            val download = latest["downloads"]?.get("server:default")
            val id = (latest["id"]?.value as? Number)?.toInt()
            val url = download?.get("url")?.value?.toString()
            val sha256 = download?.get("checksums")?.get("sha256")?.value?.toString()
            if (id == null || url == null || sha256 == null) {
                throw IllegalStateException("Unknown json schema: $buildsJson")
            }
            return PaperBuild(id, RemoteFile(URI(url), target, sha256, "SHA-256"))
        }
    }
}

internal data class PaperBuild(val id: Int, val file: RemoteFile)
