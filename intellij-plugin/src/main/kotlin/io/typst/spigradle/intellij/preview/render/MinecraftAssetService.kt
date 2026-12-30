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

package io.typst.spigradle.intellij.preview.render

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.intellij.util.io.HttpRequests
import io.typst.spigradle.intellij.SpigradleBundle
import io.typst.spigradle.intellij.preview.PreviewFiles
import io.typst.spigradle.intellij.versions.SpigradleVersionService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Item textures and models of a Minecraft version. They are Mojang's assets, so they are not shipped with the plugin:
 * the official client jar is downloaded from Mojang once per version and only the assets the preview needs are kept
 * in the IDE system directory.
 */
@Service(Service.Level.APP)
class MinecraftAssetService {
    private val mutex = Mutex()
    private val loaded = ConcurrentHashMap<String, MinecraftAssets>()
    private val json = Json { ignoreUnknownKeys = true }

    /** Returns the assets for [requestedVersion] (or the latest release), downloading them on first use; null on failure. */
    suspend fun assets(project: Project, requestedVersion: String?): MinecraftAssets? {
        val key = requestedVersion ?: LATEST
        loaded[key]?.let { return it }
        return mutex.withLock {
            loaded[key]?.let { return@withLock it }
            try {
                val version = resolveVersion(requestedVersion) ?: return@withLock cachedFallback(requestedVersion)
                val dir = cacheDir().resolve(version.id)
                if (!dir.resolve(COMPLETE_MARKER).exists()) {
                    withBackgroundProgress(project, SpigradleBundle.message("preview.assets.downloading", version.id)) {
                        download(version, dir)
                    }
                }
                MinecraftAssets(dir, version.id, requestedVersion).also { loaded[key] = it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LOG.warn("Could not prepare Minecraft assets for $requestedVersion", e)
                cachedFallback(requestedVersion)
            }
        }
    }

    fun clearCache() {
        loaded.clear()
        cacheDir().toFile().deleteRecursively()
    }

    fun cacheSizeBytes(): Long = cacheDir().toFile().walkTopDown().filter { it.isFile }.sumOf { it.length() }

    /** Offline: any version that was downloaded before is better than nothing. */
    private fun cachedFallback(requestedVersion: String?): MinecraftAssets? {
        val dirs = cacheDir().toFile().listFiles { f -> f.isDirectory && f.resolve(COMPLETE_MARKER).exists() }.orEmpty()
        val dir = dirs.firstOrNull { it.name == requestedVersion } ?: dirs.maxByOrNull { it.lastModified() } ?: return null
        return MinecraftAssets(dir.toPath(), dir.name, requestedVersion)
    }

    private data class VersionInfo(val id: String, val url: String)

    private suspend fun resolveVersion(requested: String?): VersionInfo? {
        val manifest = SpigradleVersionService.getInstance().fetch(MANIFEST) ?: return null
        val root = json.parseToJsonElement(manifest).jsonObject
        val versions = (root["versions"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        fun info(id: String?): VersionInfo? = versions.firstOrNull { it["id"]?.jsonPrimitive?.contentOrNull == id }?.let {
            VersionInfo(id!!, it["url"]?.jsonPrimitive?.contentOrNull ?: return null)
        }
        val latest = root["latest"]?.jsonObject?.get("release")?.jsonPrimitive?.contentOrNull
        return info(requested) ?: info(requested?.substringBefore('-')) ?: info(latest)
    }

    private suspend fun download(version: VersionInfo, dir: Path) = withContext(Dispatchers.IO) {
        val versionJson = json.parseToJsonElement(readUrl(version.url)).jsonObject
        val client = versionJson["downloads"]?.jsonObject?.get("client")?.jsonObject
            ?: error("No client download for ${version.id}")
        val url = client["url"]?.jsonPrimitive?.contentOrNull ?: error("No client url for ${version.id}")
        val sha1 = client["sha1"]?.jsonPrimitive?.contentOrNull

        val jar = Files.createTempFile(PreviewFiles.baseDir(), "client-${version.id}", ".jar")
        try {
            runInterruptible { HttpRequests.request(url).productNameAsUserAgent().saveToFile(jar.toFile(), null) }
            if (sha1 != null && sha1(jar) != sha1) error("Checksum mismatch for the ${version.id} client jar")
            dir.toFile().deleteRecursively()
            dir.createDirectories()
            ZipFile(jar.toFile()).use { zip ->
                for (entry in zip.entries()) {
                    if (entry.isDirectory || !wanted(entry.name)) continue
                    val target = dir.resolve(entry.name.removePrefix("assets/minecraft/"))
                    if (!target.normalize().startsWith(dir)) continue
                    target.parent.createDirectories()
                    zip.getInputStream(entry).use { input -> Files.copy(input, target) }
                }
            }
            dir.resolve(COMPLETE_MARKER).writeText(version.id)
        } finally {
            jar.deleteIfExists()
        }
    }

    private fun wanted(name: String): Boolean = WANTED_PREFIXES.any { name.startsWith(it) }

    private fun readUrl(url: String): String = HttpRequests.request(url).productNameAsUserAgent().readString()

    private fun sha1(file: Path): String {
        val digest = MessageDigest.getInstance("SHA-1")
        Files.newInputStream(file).use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun cacheDir(): Path = PreviewFiles.baseDir().resolve("minecraft-assets").createDirectories()

    companion object {
        private val LOG = logger<MinecraftAssetService>()
        private const val LATEST = "<latest>"
        private const val COMPLETE_MARKER = ".complete"
        const val MANIFEST = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"
        private val WANTED_PREFIXES = listOf(
            "assets/minecraft/items/",
            "assets/minecraft/models/",
            "assets/minecraft/textures/item/",
            "assets/minecraft/textures/block/",
            "assets/minecraft/textures/items/",
            "assets/minecraft/textures/blocks/",
            "assets/minecraft/textures/colormap/",
            "assets/minecraft/textures/misc/enchanted_glint_item.png",
            "assets/minecraft/textures/misc/enchanted_item_glint.png",
            "assets/minecraft/textures/gui/container/generic_54.png",
            "assets/minecraft/textures/font/ascii.png",
            "assets/minecraft/lang/en_us.json",
        )

        fun getInstance(): MinecraftAssetService = ApplicationManager.getApplication().service()
    }
}

/** Read access to one extracted asset directory, with image caching. */
class MinecraftAssets(val root: Path, val version: String, val requestedVersion: String?) {
    private val images = ConcurrentHashMap<String, java.util.Optional<java.awt.image.BufferedImage>>()
    private val jsons = ConcurrentHashMap<String, java.util.Optional<JsonObject>>()
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    val language: Map<String, String> by lazy {
        val file = root.resolve("lang/en_us.json")
        if (!file.exists()) emptyMap()
        else runCatching {
            json.parseToJsonElement(file.readText()).jsonObject.mapValues { it.value.jsonPrimitive.contentOrNull.orEmpty() }
        }.getOrDefault(emptyMap())
    }

    /** `textures/block/stone.png` relative to `assets/minecraft/`. */
    fun image(relativePath: String): java.awt.image.BufferedImage? = images.computeIfAbsent(relativePath) {
        val file = root.resolve(relativePath)
        java.util.Optional.ofNullable(if (file.exists()) runCatching { javax.imageio.ImageIO.read(file.toFile()) }.getOrNull() else null)
    }.orElse(null)

    fun json(relativePath: String): JsonObject? = jsons.computeIfAbsent(relativePath) {
        val file = root.resolve(relativePath)
        java.util.Optional.ofNullable(
            if (file.exists()) runCatching { json.parseToJsonElement(file.readText()).jsonObject }.getOrNull() else null
        )
    }.orElse(null)

    /** The English name of an item id, e.g. `minecraft:diamond_sword` -> `Diamond Sword`. */
    fun displayName(key: String): String {
        val path = key.substringAfter(':')
        return language["item.minecraft.$path"] ?: language["block.minecraft.$path"]
            ?: path.split('_').joinToString(" ") { part -> part.replaceFirstChar { it.uppercaseChar() } }
    }
}
