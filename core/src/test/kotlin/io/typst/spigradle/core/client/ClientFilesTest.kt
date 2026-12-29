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

import io.typst.spigradle.core.RemoteFile
import io.typst.spigradle.core.YamlValue
import java.net.URI
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ClientFilesTest {
    private val windows = ClientOs("windows", "amd64")
    private val mac = ClientOs("osx", "aarch64")
    private val librariesDir = Path.of("libraries")

    private val version = YamlValue.parseJson(
        """
        {
          "arguments": {
            "jvm": [
              {"rules": [{"action": "allow", "os": {"name": "osx"}}], "value": ["-XstartOnFirstThread"]},
              {"rules": [{"action": "allow", "os": {"name": "windows"}}], "value": "-XX:HeapDumpPath=dump"},
              {"rules": [{"action": "allow", "os": {"arch": "x86"}}], "value": ["-Xss1M"]},
              "-Djava.library.path=${'$'}{natives_directory}",
              "-cp",
              "${'$'}{classpath}"
            ]
          },
          "libraries": [
            {
              "name": "org.ow2.asm:asm:9.6",
              "downloads": {"artifact": {"path": "org/ow2/asm/asm/9.6/asm-9.6.jar", "sha1": "aa", "url": "https://example.com/asm.jar"}}
            },
            {
              "name": "org.lwjgl:lwjgl:3.3.3:natives-macos",
              "downloads": {"artifact": {"path": "lwjgl-natives.jar", "sha1": "bb", "url": "https://example.com/natives.jar"}},
              "rules": [{"action": "allow", "os": {"name": "osx"}}]
            }
          ]
        }
        """.trimIndent()
    )

    @Test
    fun `jvm args are chosen by the operating system`() {
        assertEquals(
            listOf("-XX:HeapDumpPath=dump", "-Djava.library.path=\${natives_directory}"),
            findJvmArgs(version, windows)
        )
        assertEquals(
            listOf("-XstartOnFirstThread", "-Djava.library.path=\${natives_directory}"),
            findJvmArgs(version, mac)
        )
    }

    @Test
    fun `libraries are chosen by the operating system`() {
        assertEquals(listOf("org.ow2.asm:asm"), findMinecraftLibraries(version, windows, librariesDir).map { it.key })
        assertEquals(
            listOf("org.ow2.asm:asm", "org.lwjgl:lwjgl:natives-macos"),
            findMinecraftLibraries(version, mac, librariesDir).map { it.key }
        )
    }

    @Test
    fun `rules`() {
        fun rules(json: String) = YamlValue.parseJson(json).asList()
        assertTrue(isAllowed(null, windows))
        assertTrue(isAllowed(rules("""[{"action": "allow"}]"""), windows))
        // the last matching rule wins
        val exceptMac = rules("""[{"action": "allow"}, {"action": "disallow", "os": {"name": "osx"}}]""")
        assertTrue(isAllowed(exceptMac, windows))
        assertFalse(isAllowed(exceptMac, mac))
        assertFalse(isAllowed(rules("""[{"action": "allow", "features": {"is_demo_user": true}}]"""), windows))
    }

    @Test
    fun `fabric libraries are resolved against their repository`() {
        val profile = YamlValue.parseJson(
            """{"libraries": [{"name": "net.fabricmc:fabric-loader:0.20.1", "url": "https://maven.fabricmc.net/"}]}"""
        )
        val file = findFabricLibraries(profile, librariesDir).single().file
        assertEquals(
            "https://maven.fabricmc.net/net/fabricmc/fabric-loader/0.20.1/fabric-loader-0.20.1.jar",
            file.url.toString()
        )
        assertEquals(
            Path.of("libraries/net/fabricmc/fabric-loader/0.20.1/fabric-loader-0.20.1.jar"),
            file.target
        )
        assertNull(file.checksum)
    }

    @Test
    fun `strongest checksum of a fabric library is used`() {
        fun checksum(hashes: String) = findFabricLibraries(
            YamlValue.parseJson("{\"libraries\": [{\"name\": \"a:b:1\", \"url\": \"https://example.com\", $hashes}]}"), librariesDir
        ).single().file.let { it.checksum to it.algorithm }

        assertEquals("aa" to "SHA-1", checksum("\"sha1\": \"aa\""))
        assertEquals("cc" to "SHA-512", checksum("\"sha1\": \"aa\", \"sha256\": \"bb\", \"sha512\": \"cc\""))
    }

    @Test
    fun `files can't be written out of their directory`() {
        val library = YamlValue.parseJson(
            """{"libraries": [{"name": "a:b:1", "downloads": {"artifact": {"path": "../b.jar", "sha1": "aa", "url": "https://example.com"}}}]}"""
        )
        assertFailsWith<IllegalStateException> { findMinecraftLibraries(library, windows, librariesDir) }
        val fabricLibrary = YamlValue.parseJson("""{"libraries": [{"name": "a:../../../b:1", "url": "https://example.com"}]}""")
        assertFailsWith<IllegalStateException> { findFabricLibraries(fabricLibrary, librariesDir) }
        val assets = YamlValue.parseJson("""{"objects": {"a.ogg": {"hash": "../../a"}}}""")
        assertFailsWith<IllegalStateException> { findAssets(assets, Path.of("objects")) }
        val mods = YamlValue.parseJson(
            """[{"version_type": "release", "date_published": "1", "files": [{"filename": "../a.jar", "url": "https://example.com", "hashes": {"sha512": "h"}}]}]"""
        )
        assertFailsWith<IllegalStateException> { findModrinthFile(mods, Path.of("mods")) }
    }

    @Test
    fun `assets with the same content are downloaded once`() {
        val index = YamlValue.parseJson(
            """{"objects": {"a.ogg": {"hash": "ab12", "size": 1}, "b.ogg": {"hash": "ab12", "size": 1}}}"""
        )
        val asset = findAssets(index, Path.of("objects")).single()
        assertEquals("https://resources.download.minecraft.net/ab/ab12", asset.url.toString())
        assertEquals(Path.of("objects/ab/ab12"), asset.target)
    }

    @Test
    fun `newest release is chosen from Modrinth`() {
        fun version(number: String, type: String, date: String) = """
            {
              "version_number": "$number", "version_type": "$type", "date_published": "$date",
              "files": [
                {"filename": "$number-sources.jar", "url": "https://example.com/s", "primary": false, "hashes": {"sha512": "s"}},
                {"filename": "$number.jar", "url": "https://example.com/$number", "primary": true, "hashes": {"sha512": "h"}}
              ]
            }
        """.trimIndent()

        val versions = YamlValue.parseJson(
            listOf(
                version("1.2.0+1.21.8", "beta", "2026-03-01"),
                version("1.0.0+1.21.8", "release", "2026-01-01"),
                version("1.1.0+1.21.8", "release", "2026-02-01"),
            ).joinToString(",", "[", "]")
        )
        val modsDir = Path.of("mods")
        assertEquals(
            RemoteFile(URI("https://example.com/1.1.0+1.21.8"), Path.of("mods/1.1.0+1.21.8.jar"), "h", "SHA-512"),
            findModrinthFile(versions, modsDir)
        )
        assertNull(findModrinthFile(YamlValue.parseJson("[]"), modsDir))
    }

    @Test
    fun `launch file is read back as written`() {
        val launch = ClientLaunch(
            "Main", listOf("C:\\한글 dir\\a.jar"), listOf("mod.jar"),
            listOf("-DFabricMcEmu= net.minecraft.client.main.Main "), "assets", "26"
        )
        assertEquals(launch, ClientLaunch.parse(launch.toJson()))
        assertFalse(launch.isComplete())
    }
}
