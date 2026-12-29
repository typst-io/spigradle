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

package io.typst.spigradle.debug

import io.typst.spigradle.core.YamlValue
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Properties
import java.util.zip.ZipFile

/**
 * Whether the user has agreed to the EULA of Minecraft in [eulaTxt], which the server writes too.
 */
internal fun isEulaAccepted(eulaTxt: File): Boolean =
    eulaTxt.isFile && Properties().apply { eulaTxt.reader().use { load(it) } }
        .getProperty("eula").orEmpty().trim().equals("true", ignoreCase = true)

/**
 * Deletes the jars next to [jar] that are the same plugin, e.g. of the last version: the server would load only one of them.
 *
 * @param onFailure called with a jar that can't be deleted, which a running server may be using
 */
internal fun deleteOtherJars(jar: File, onFailure: (File, IOException) -> Unit) {
    val name = findPluginName(jar) ?: return
    val others = jar.parentFile.listFiles { file ->
        // the names may only differ in their case, which is the same file on Windows
        file.isFile && file.extension == "jar" && !Files.isSameFile(file.toPath(), jar.toPath())
    }.orEmpty()
    for (other in others) {
        if (findPluginName(other) != name) continue
        try {
            Files.delete(other.toPath())
        } catch (e: IOException) {
            onFailure(other, e)
        }
    }
}

/**
 * The name in the `plugin.yml` of [jar], or null if it has none that can be read.
 */
private fun findPluginName(jar: File): String? = try {
    ZipFile(jar).use { zip ->
        zip.getEntry("plugin.yml")?.let { entry ->
            YamlValue.parse(zip.getInputStream(entry).use { it.readBytes() }.decodeToString()).get("name").value?.toString()
        }
    }
} catch (_: Exception) {
    null
}
