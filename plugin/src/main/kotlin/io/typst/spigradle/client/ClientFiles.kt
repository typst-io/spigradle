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

import groovy.json.JsonOutput
import io.typst.spigradle.RemoteFile
import io.typst.spigradle.YamlValue
import io.typst.spigradle.resolveInside
import java.io.File
import java.net.URI
import java.nio.file.Path

/**
 * A library of the client: [name] is its Maven coordinates.
 */
internal data class ClientLibrary(val name: String, val file: RemoteFile) {
    /**
     * The coordinates without the version: `group:artifact[:classifier]`
     */
    val key: String
        get() = name.split(":").filterIndexed { i, _ -> i != 2 }.joinToString(":")
}

/**
 * Everything [ClientRunTask] needs to know about the downloaded files to start the client.
 */
internal data class ClientLaunch(
    val mainClass: String,
    val classpath: List<String>,
    val mods: List<String>,
    /** May contain the placeholders of the version JSON, e.g. `${natives_directory}`. */
    val jvmArgs: List<String>,
    val assetsDir: String,
    val assetIndex: String,
) {
    /**
     * Whether the files are still there. The assets aren't checked one by one: a launch file is written after all
     * of them are downloaded.
     */
    fun isComplete(): Boolean =
        (classpath + mods + "$assetsDir/indexes/$assetIndex.json").all { File(it).isFile }

    fun toJson(): String = JsonOutput.toJson(
        mapOf(
            "mainClass" to mainClass,
            "classpath" to classpath,
            "mods" to mods,
            "jvmArgs" to jvmArgs,
            "assetsDir" to assetsDir,
            "assetIndex" to assetIndex,
        )
    )

    companion object {
        fun parse(json: String): ClientLaunch {
            val value = YamlValue.parseJson(json)
            return ClientLaunch(
                value.string("mainClass"),
                value.strings("classpath"),
                value.strings("mods"),
                value.strings("jvmArgs"),
                value.string("assetsDir"),
                value.string("assetIndex"),
            )
        }
    }
}

/**
 * The operating system as named by the rules of the version JSON.
 */
internal data class ClientOs(val name: String, val arch: String) {
    companion object {
        fun current(): ClientOs {
            val name = System.getProperty("os.name").lowercase()
            return ClientOs(
                when {
                    "windows" in name -> "windows"
                    "mac" in name -> "osx"
                    else -> "linux"
                },
                System.getProperty("os.arch"),
            )
        }
    }
}

internal fun YamlValue.string(key: String): String =
    get(key).value?.toString() ?: throw IllegalStateException("Missing '$key' in $value")

internal fun YamlValue.strings(key: String): List<String> =
    get(key).asList().orEmpty().map { it.value.toString() }

/**
 * Whether [rules] allow [os]: the last matching rule wins, and nothing is allowed without a matching rule.
 *
 * Rules about launcher features, such as the demo mode, never match, because none of them is used.
 */
internal fun isAllowed(rules: List<YamlValue>?, os: ClientOs): Boolean {
    if (rules == null) return true
    return rules.lastOrNull { rule ->
        val ruleOs = rule.get("os")
        val name = ruleOs.get("name").value
        val arch = ruleOs.get("arch").value
        rule.get("features").value == null && (name == null || name == os.name) && (arch == null || arch == os.arch)
    }?.get("action")?.value == "allow"
}

/**
 * The JVM arguments of the version JSON, without the classpath.
 */
internal fun findJvmArgs(version: YamlValue, os: ClientOs): List<String> =
    version.get("arguments").get("jvm").asList().orEmpty()
        .flatMap { arg ->
            when {
                arg.value is String -> listOf(arg.value)
                !isAllowed(arg.get("rules").asList(), os) -> emptyList()
                arg.get("value").value is List<*> -> arg.strings("value")
                else -> listOf(arg.string("value"))
            }
        }
        .filter { it != "-cp" && it != "\${classpath}" }

internal fun findMinecraftLibraries(version: YamlValue, os: ClientOs, librariesDir: Path): List<ClientLibrary> =
    version.get("libraries").asList().orEmpty().mapNotNull { library ->
        val artifact = library.get("downloads").get("artifact")
        if (artifact.value == null || !isAllowed(library.get("rules").asList(), os)) {
            null
        } else {
            ClientLibrary(
                library.string("name"),
                RemoteFile(
                    URI(artifact.string("url")),
                    librariesDir.resolveInside(artifact.string("path")),
                    artifact.string("sha1"),
                    "SHA-1",
                ),
            )
        }
    }

/**
 * The libraries of a launcher profile of [Fabric Meta](https://github.com/FabricMC/fabric-meta).
 */
internal fun findFabricLibraries(profile: YamlValue, librariesDir: Path): List<ClientLibrary> =
    profile.get("libraries").asList().orEmpty().map { library ->
        val name = library.string("name")
        val path = mavenPath(name)
        val (checksum, algorithm) = FABRIC_CHECKSUMS.firstNotNullOfOrNull { (key, algorithm) ->
            library.get(key).value?.let { it.toString() to algorithm }
        } ?: (null to "SHA-256")
        ClientLibrary(
            name,
            RemoteFile(
                URI(library.string("url").removeSuffix("/") + "/" + path),
                librariesDir.resolveInside(path),
                checksum,
                algorithm,
            ),
        )
    }

private val FABRIC_CHECKSUMS: List<Pair<String, String>> =
    listOf("sha512" to "SHA-512", "sha256" to "SHA-256", "sha1" to "SHA-1")

/**
 * The path of `group:artifact:version[:classifier]` in a Maven repository.
 */
internal fun mavenPath(name: String): String {
    val parts = name.split(":")
    val (group, artifact, version) = parts
    val classifier = parts.getOrNull(3)?.let { "-$it" }.orEmpty()
    return "${group.replace('.', '/')}/$artifact/$version/$artifact-$version$classifier.jar"
}

/**
 * The files of an asset index, stored by their hash.
 */
internal fun findAssets(index: YamlValue, objectsDir: Path): List<RemoteFile> =
    index.get("objects").asMap().orEmpty().values
        .map { it.string("hash") }
        .distinct()
        .map { hash ->
            val path = "${hash.take(2)}/$hash"
            RemoteFile(
                URI("https://resources.download.minecraft.net/$path"),
                objectsDir.resolveInside(path),
                hash,
                "SHA-1",
            )
        }

/**
 * The mod file of the newest version among [versions] of the [Modrinth](https://modrinth.com) API, preferring
 * releases to betas.
 */
internal fun findModrinthFile(versions: YamlValue, modsDir: Path): RemoteFile? {
    val version = versions.asList().orEmpty()
        .maxWithOrNull(
            compareBy<YamlValue> { it.string("version_type") == "release" }
                .thenBy { it.string("date_published") }
        ) ?: return null
    val files = version.get("files").asList().orEmpty()
    val file = files.firstOrNull { it.get("primary").value == true } ?: files.firstOrNull() ?: return null
    return RemoteFile(
        URI(file.string("url")),
        modsDir.resolveInside(file.string("filename")),
        file.get("hashes").string("sha512"),
        "SHA-512",
    )
}
