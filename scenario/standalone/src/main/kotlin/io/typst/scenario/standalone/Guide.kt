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

/**
 * How to write a scenario: the skill of the SDK, with what is only true for `scenario.jar`.
 */
internal object Guide {
    private val PLACEHOLDER = Regex("<<([a-z-]+)>>")
    private val VALUES = mapOf(
        "name" to "scenario",
        "folder" to "the folder of the project, where `build/libs` or `target` is",
        "command" to "java -jar scenario.jar",
        "player" to "Player",
        "log" to ".scenario/server/logs/latest.log",
        "games" to """
            - A run starts the server and the client if they are off, and joins. They go on running: `java -jar scenario.jar stop` stops them.
            - The first run downloads them, which takes some minutes: run it in the background if your shell has a time limit.
            - There is only one player, and the name is always `Player`.
            - The plugin is the jar in `build/libs` or `target`. Build it before you run a scenario: the server is restarted by itself if the jar has changed.
            - Options go before the file: `--plugin <jar>` for another jar, repeated for several, `--minecraft <version>`, and `--window` to show the client. Use the same ones each time, since the games are restarted if they change.
            - The first time on a computer, the user has to agree to the EULA of Minecraft (${Eula.URL}): the tool tells you. Ask them then, and wait. Never agree for them, and run `echo y | java -jar scenario.jar` only after they have said yes.
        """.trimIndent(),
    )

    fun read(): String {
        val template = Guide::class.java.getResourceAsStream("/io/typst/scenario/SKILL.md")?.use { it.readBytes().decodeToString() }
            ?: throw IllegalStateException("This build of scenario.jar doesn't contain the guide")
        val guide = PLACEHOLDER.replace(template) { match ->
            VALUES[match.groupValues[1]] ?: throw IllegalStateException("Unknown placeholder in the guide: ${match.value}")
        }
        // the comments of the SDK have an example of their own
        return guide.replace("client(\"alice\")", "client(\"${VALUES["player"]}\")")
    }
}
