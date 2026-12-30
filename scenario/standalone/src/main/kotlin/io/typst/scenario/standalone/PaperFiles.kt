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

package io.typst.scenario.standalone

import java.io.File
import java.io.IOException
import java.util.jar.JarFile

/**
 * What the jar of Paper has unpacked, to start the server without the jar: it reads all the files each time to check them,
 * and the JVM can only cache the classes that its own class loader loads.
 *
 * @param options what the manifest of the jar asks the JVM for
 */
internal data class PaperFiles(val mainClass: String, val classPath: List<File>, val options: List<String>) {
    companion object {
        private val OPTIONS = mapOf(
            "Enable-Native-Access" to "--enable-native-access=",
            "Add-Exports" to "--add-exports=",
            "Add-Opens" to "--add-opens=",
        )

        /**
         * @return null if the [jar] hasn't unpacked them yet, or in another way than the versions since 1.18
         */
        fun find(jar: File): PaperFiles? = try {
            JarFile(jar).use { zip ->
                fun read(name: String): String? = zip.getEntry("META-INF/$name")
                    ?.let { entry -> zip.getInputStream(entry).use { it.readBytes() } }?.decodeToString()

                // each line has the hash, the name and the path
                fun list(name: String): List<File>? = read("$name.list")?.lines()?.filter { it.isNotBlank() }
                    ?.map { jar.resolveSibling(name).resolve(it.split('\t')[2]) }

                val mainClass = read("main-class")?.trim()
                val versions = list("versions")
                val libraries = list("libraries")
                val attributes = zip.manifest?.mainAttributes
                if (mainClass == null || versions == null || libraries == null) return null
                val options = OPTIONS.flatMap { (attribute, option) ->
                    attributes?.getValue(attribute)?.split(' ').orEmpty().filter { it.isNotEmpty() }
                        .map { option + if (attribute == "Enable-Native-Access") it else "$it=ALL-UNNAMED" }
                }
                PaperFiles(mainClass, versions + libraries, options).takeIf { files -> files.classPath.all { it.isFile } }
            }
        } catch (_: IOException) {
            null
        } catch (_: IndexOutOfBoundsException) {
            null
        }
    }
}
