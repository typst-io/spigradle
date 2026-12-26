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

package io.typst.spigradle.mcp

import org.gradle.api.GradleException
import java.io.File

/**
 * The files to register the MCP server in.
 *
 * @property reason why they are chosen, if the user may not expect it
 */
internal data class McpTargets(val files: Set<File>, val reason: String? = null) {
    companion object {
        /**
         * Registers it by itself only if there is nothing to choose, since a wrong file is left in the project of the user.
         *
         * @param chosen the files that the user has chosen
         * @param registered the files that it's already registered in. They have to be updated, or they would still have
         * the path of the old version, which gets deleted
         * @throws GradleException if the user has to choose
         */
        fun find(chosen: Set<File>, registered: Set<File>, rootDir: File, homeDir: File): McpTargets {
            if (chosen.isNotEmpty() || registered.isNotEmpty()) return McpTargets(chosen + registered)

            // not the directories: Codex also has its skills in `.agents`, for example
            val inProject = McpAgent.entries.filter { it.getConfigFile(rootDir).isFile }
            // what is on the computer says less about the project than its files
            val found = inProject.ifEmpty { McpAgent.entries.filter { it.isInHome(homeDir) } }
            if (found.size > 1) {
                val place = if (inProject.isEmpty()) "in $homeDir" else "with a file in this project"
                val options = found.map { "--agent=${it.optionValue}" }
                throw GradleException(
                    """
                    Found several AI tools $place: ${found.joinToString { it.optionValue }}.
                    Nothing was changed. Choose where to register the MCP server, for example:
                      ./gradlew ${McpSetupTask.TASK_NAME} ${options[0]}
                      ./gradlew ${McpSetupTask.TASK_NAME} ${options[0]} ${options[1]}
                    """.trimIndent()
                )
            }
            val agent = found.firstOrNull() ?: McpAgent.CLAUDE
            val reason = "Only ${agent.optionValue} is found in $homeDir, choose others with --agent"
            return McpTargets(setOf(agent.getConfigFile(rootDir)), reason.takeIf { inProject.isEmpty() && found.isNotEmpty() })
        }
    }
}
