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

/**
 * What the user has to do something about, as the message tells.
 */
internal class SetupException(message: String) : RuntimeException(message)

/**
 * What is written behind `java -jar scenario.jar`.
 *
 * @param target the file or folder to run, or what else to do, e.g. `stop`; null if there is none
 * @param plugins the paths of the jars to test, empty to look for one
 * @param version the version of Minecraft
 * @param isHidden whether the client has no window and no sound
 */
internal data class Arguments(
    val target: String? = null,
    val plugins: List<String> = emptyList(),
    val version: String = DEFAULT_VERSION,
    val isHidden: Boolean = true,
) {
    /**
     * The command that has these arguments, for a message that tells what to run.
     */
    fun toCommand(): String =
        (listOf("java -jar scenario.jar") + toArgs().map { if (PLAIN.matches(it)) it else "\"$it\"" }).joinToString(" ")

    /**
     * What [parse] makes the same arguments of.
     */
    fun toArgs(): List<String> =
        plugins.flatMap { listOf("--plugin", it) } +
                (if (version == DEFAULT_VERSION) emptyList() else listOf("--minecraft", version)) +
                (if (isHidden) emptyList() else listOf("--window")) +
                listOfNotNull(target)

    companion object {
        // the only one that the SDK was checked with in the real game
        const val DEFAULT_VERSION = "26.1.2"
        const val HELP = "--help"

        val USAGE = """
            Usage: java -jar scenario.jar [options] <file.java> | <folder> | - | guide | stop
              -      runs the code from the standard input
              guide  prints how to write a scenario, with all the functions: read it first if you are an AI
              stop   stops the server and the client, which go on running after a scenario

            Options:
              --plugin <jar>         the plugin to test, repeat it for several; else the only one in build/libs or target
              --minecraft <version>  the version of Minecraft, else $DEFAULT_VERSION
              --window               shows the window of the client, and plays its sound

            The first run downloads the games. Use the same options each time: the games are restarted if they change.
        """.trimIndent()

        // means the same in every shell without quotes, unlike e.g. a comma in PowerShell or a backslash in Bash
        private val PLAIN = Regex("[\\p{L}\\p{N}_./:+-]+")

        /**
         * @throws SetupException if there is a mistake in the [args]
         */
        fun parse(args: List<String>): Arguments {
            val rest = ArrayDeque(args)
            val targets = mutableListOf<String>()
            var arguments = Arguments()
            while (rest.isNotEmpty()) {
                val arg = rest.removeFirst()
                if (arg == "-" || arg == HELP || !arg.startsWith("-")) {
                    targets += arg
                    continue
                }
                val name = arg.substringBefore('=')
                fun value(): String {
                    val value = if ('=' in arg) arg.substringAfter('=') else rest.removeFirstOrNull()?.takeIf { !it.startsWith("-") }
                    return value?.takeIf { it.isNotBlank() } ?: throw mistake("$name needs a value")
                }
                arguments = when (name) {
                    "--plugin" -> arguments.copy(plugins = arguments.plugins + value())
                    "--minecraft" -> arguments.copy(version = value())
                    "--window" -> if (arg == name) arguments.copy(isHidden = false) else throw mistake("$name has no value")
                    else -> throw mistake("Unknown option $name")
                }
            }
            if (targets.size > 1) {
                throw mistake(
                    "Only one file or folder can run at once, but there are: ${targets.joinToString(", ")}. " +
                            "Several plugins need a --plugin each"
                )
            }
            if (!ClientInstaller.isSupported(arguments.version)) {
                throw SetupException(
                    "Minecraft ${ClientInstaller.MINIMUM_VERSION} or higher is needed, but --minecraft is ${arguments.version}"
                )
            }
            return arguments.copy(target = targets.singleOrNull())
        }

        private fun mistake(message: String) = SetupException("$message\n\n$USAGE")
    }
}
