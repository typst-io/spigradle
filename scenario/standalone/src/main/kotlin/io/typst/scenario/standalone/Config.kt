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

import io.typst.spigradle.core.client.ClientInstaller
import java.io.File
import java.io.StringReader
import java.util.Properties

/**
 * What the user has to do something about, as the message tells.
 */
internal class SetupException(message: String) : RuntimeException(message)

/**
 * The optional `scenario.properties` in the folder that the scenarios run in.
 *
 * @param plugins the paths of the jars to test, empty to look for one
 * @param version the version of Minecraft
 * @param isHidden whether the client has no window and no sound
 */
internal data class Config(
    val plugins: List<String> = emptyList(),
    val version: String = DEFAULT_VERSION,
    val isHidden: Boolean = true,
) {
    companion object {
        const val FILE_NAME = "scenario.properties"

        // the only one that the SDK was checked with in the real game
        const val DEFAULT_VERSION = "26.1.2"
        private val KEYS = listOf("plugin", "version", "hidden")

        fun read(folder: File): Config {
            val file = folder.resolve(FILE_NAME)
            if (!file.isFile) return Config()
            // a backslash of a Windows path would escape the next letter
            val properties = Properties().apply { load(StringReader(file.readText().replace('\\', '/'))) }
            val values = properties.stringPropertyNames().associateWith { properties.getProperty(it).trim() }
            (values.keys - KEYS).firstOrNull()?.let {
                throw SetupException("Unknown property '$it' in $FILE_NAME. There are: ${KEYS.joinToString(", ")}")
            }
            fun boolean(key: String, default: Boolean): Boolean = when (val value = values[key]) {
                null -> default
                "true" -> true
                "false" -> false
                else -> throw SetupException("'$key' in $FILE_NAME has to be true or false, but is '$value'")
            }

            val version = values["version"] ?: DEFAULT_VERSION
            if (!ClientInstaller.isSupported(version)) {
                throw SetupException(
                    "Minecraft ${ClientInstaller.MINIMUM_VERSION} or higher is needed, but 'version' in $FILE_NAME is '$version'"
                )
            }
            return Config(
                values["plugin"].orEmpty().split(",").map { it.trim() }.filter { it.isNotEmpty() },
                version,
                boolean("hidden", true),
            )
        }
    }
}
