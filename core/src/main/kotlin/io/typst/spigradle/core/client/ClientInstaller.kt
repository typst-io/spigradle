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

import io.typst.spigradle.core.HttpStatusException
import io.typst.spigradle.core.InstallLog
import io.typst.spigradle.core.RemoteFile
import io.typst.spigradle.core.YamlValue
import io.typst.spigradle.core.encodePathSegment
import io.typst.spigradle.core.fetchHttpGetAsString
import io.typst.spigradle.core.replaceFile
import io.typst.spigradle.core.resolveInside
import io.typst.spigradle.core.retryHttp
import io.typst.spigradle.core.string
import io.typst.spigradle.core.strings
import java.lang.module.ModuleDescriptor
import java.net.URI
import java.net.URLEncoder
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Downloads the Minecraft client, Fabric Loader and the mods from others that the client needs.
 *
 * - The client, its libraries and its assets come from Mojang, about 500 MB for the first version.
 * - Fabric Loader comes from the Maven repository of Fabric.
 * - The mods are Fabric API from Modrinth, and [DevAuth](https://github.com/DJtheRedstoner/DevAuth), which signs in
 *   to a Microsoft account.
 *
 * @param version the Minecraft version, see [isSupported]
 * @param cacheDir where all of them are kept, for every version
 */
class ClientInstaller(
    private val version: String,
    private val fabricLoaderVersion: String,
    private val cacheDir: Path,
    private val log: InstallLog,
) {
    /**
     * Whether [install] has written [launchFile], and what it has downloaded is still there.
     */
    fun isInstalled(launchFile: Path): Boolean = readLaunch(launchFile)?.isComplete() == true

    /**
     * Downloads what isn't there yet.
     *
     * @param launchFile where the [ClientLaunch] is written to, after everything is downloaded
     */
    fun install(launchFile: Path) {
        val librariesDir = cacheDir.resolve("libraries")
        val assetsDir = cacheDir.resolve("assets")
        val modsDir = cacheDir.resolve("mods")
        val versionDir = cacheDir.resolve("versions/$version")
        val os = ClientOs.current()

        // the mods come first: they tell whether the version is supported before the big downloads start
        val mods = findMods(modsDir)
        val minecraft = fetchVersion()
        val fabric = fetchJson(
            "https://meta.fabricmc.net/v2/versions/loader/${encodePathSegment(version)}/" +
                    "${encodePathSegment(fabricLoaderVersion)}/profile/json"
        )

        val fabricLibraries = findFabricLibraries(fabric, librariesDir).map { it.copy(file = withChecksum(it.file)) }
        // Fabric needs its own versions, and refuses to start if a library is on the classpath twice
        val fabricKeys = fabricLibraries.map { it.key }.toSet()
        val minecraftLibraries = findMinecraftLibraries(minecraft, os, librariesDir).filter { it.key !in fabricKeys }
        val libraries = (fabricLibraries + minecraftLibraries).map { it.file }
        val clientJar = minecraft.get("downloads").get("client").let {
            RemoteFile(URI(it.string("url")), versionDir.resolve("client.jar"), it.string("sha1"), "SHA-1")
        }
        val assetIndex = minecraft.get("assetIndex")
        val assetIndexFile = RemoteFile(
            URI(assetIndex.string("url")),
            assetsDir.resolve("indexes").resolveInside("${assetIndex.string("id")}.json"),
            assetIndex.string("sha1"),
            "SHA-1",
        )

        log.progress("Downloading the Minecraft $version client")
        downloadAll(libraries + clientJar + assetIndexFile + mods)
        val assets = findAssets(YamlValue.parseJson(Files.readString(assetIndexFile.target)), assetsDir.resolve("objects"))
        downloadAll(assets, "assets")

        val launch = ClientLaunch(
            fabric.string("mainClass"),
            (libraries + clientJar).map { it.target.toString() }.distinct(),
            mods.map { it.target.toString() },
            findJvmArgs(minecraft, os) + fabric.get("arguments").strings("jvm"),
            assetsDir.toString(),
            assetIndex.string("id"),
        )
        replaceFile(launchFile) { Files.writeString(it, launch.toJson()) }
    }

    /**
     * @return null if there is no launch file, or it's broken and has to be written again
     */
    private fun readLaunch(launchFile: Path): ClientLaunch? {
        if (!Files.isRegularFile(launchFile)) return null
        return try {
            ClientLaunch.parse(Files.readString(launchFile))
        } catch (e: Exception) {
            log.debug("Ignoring the broken file $launchFile", e)
            null
        }
    }

    /**
     * Fabric Meta doesn't tell the checksum of Fabric Loader itself, but its Maven repository does.
     */
    private fun withChecksum(file: RemoteFile): RemoteFile {
        if (file.checksum != null) return file
        val checksum = try {
            fetchText("${file.url}.sha256").trim()
        } catch (e: HttpStatusException) {
            if (e.status != 404) throw e
            return file
        }
        return file.copy(checksum = checksum, algorithm = "SHA-256")
    }

    private fun fetchVersion(): YamlValue {
        val manifest = fetchJson("https://piston-meta.mojang.com/mc/game/version_manifest_v2.json")
        val found = manifest.get("versions").asList().orEmpty().firstOrNull { it.get("id").value == version }
            ?: throw IllegalStateException("Unknown Minecraft version: $version")
        return fetchJson(found.string("url"))
    }

    private fun findMods(modsDir: Path): List<RemoteFile> {
        val fabricApi = findModrinthFile(fetchModrinthVersions("fabric-api"), modsDir)
            ?: throw IllegalStateException("Fabric API doesn't support Minecraft $version")
        return listOf(
            fabricApi,
            RemoteFile(DEV_AUTH_URL, modsDir.resolve("DevAuth-fabric-1.2.2.jar"), DEV_AUTH_SHA256, "SHA-256"),
        )
    }

    private fun fetchModrinthVersions(project: String): YamlValue {
        val query = mapOf(
            "loaders" to "[\"fabric\"]",
            "game_versions" to "[\"$version\"]",
            "include_changelog" to "false",
        ).entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, Charsets.UTF_8)}" }
        return fetchJson("https://api.modrinth.com/v2/project/$project/version?$query")
    }

    private fun fetchJson(url: String): YamlValue =
        YamlValue.parseJson(fetchText(url))

    private fun fetchText(url: String): String =
        URI(url).let { uri -> retryHttp(uri) { fetchHttpGetAsString(uri).body() } }

    /**
     * Downloads the [files] that aren't there yet, many at once since most of them are small.
     */
    private fun downloadAll(files: List<RemoteFile>, progressName: String? = null) {
        val missing = files.distinctBy { it.target }.filter { !it.isDownloaded() }
        val count = AtomicInteger()
        val executor = Executors.newFixedThreadPool(32)
        try {
            val futures = missing.map { file ->
                executor.submit {
                    file.download()
                    val done = count.incrementAndGet()
                    if (progressName != null && done % 1000 == 0) {
                        log.progress("Downloaded $done of ${missing.size} $progressName")
                    }
                }
            }
            futures.forEach { it.get() }
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        } finally {
            executor.shutdownNow()
        }
    }

    companion object {
        /**
         * The lowest version that scenario-fabric supports: the names in the game are readable since then.
         */
        const val MINIMUM_VERSION = "26.1"

        const val DEFAULT_FABRIC_LOADER_VERSION = "0.20.1"

        private val DEV_AUTH_URL =
            URI("https://github.com/DJtheRedstoner/DevAuth/releases/download/v1.2.2/DevAuth-fabric-1.2.2.jar")
        private const val DEV_AUTH_SHA256 = "e388532cfc0d78e7d4d6c0ed1995f7c5ab17350486d86bf60ff177cce8822af1"

        // despite its name it compares any version, and 26.1-rc-1 is lower than 26.1
        fun isSupported(version: String): Boolean = try {
            ModuleDescriptor.Version.parse(version) >= ModuleDescriptor.Version.parse(MINIMUM_VERSION)
        } catch (_: IllegalArgumentException) {
            false // not a version, e.g. "latest"
        }
    }
}
