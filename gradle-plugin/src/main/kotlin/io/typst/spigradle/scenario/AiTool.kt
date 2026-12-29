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

package io.typst.spigradle.scenario

import java.io.File

/**
 * The AI tools that [ScenarioSetupTask] knows.
 */
enum class AiTool(internal val skillsPath: String, private val homePaths: List<String>) {
    /**
     * Claude Code, which only looks for skills in its own directory.
     */
    CLAUDE(".claude/skills", listOf(".claude", ".claude.json")),

    /**
     * Codex, which looks for skills where the other tools do too.
     */
    CODEX(".agents/skills", listOf(".codex")),

    /**
     * Antigravity, which looks for skills where the other tools do too.
     */
    ANTIGRAVITY(".agents/skills", listOf(".gemini/config"));

    /**
     * Whether it has been used on this computer. It may be uninstalled already.
     */
    internal fun isInHome(homeDir: File): Boolean = homePaths.any { homeDir.resolve(it).exists() }

    companion object {
        /**
         * The tools to install the skill for: the [chosen] ones, or else all that have been used on this computer.
         */
        internal fun find(chosen: List<AiTool>, homeDir: File): List<AiTool> =
            chosen.ifEmpty { entries.filter { it.isInHome(homeDir) } }.ifEmpty { listOf(CLAUDE) }
    }
}
