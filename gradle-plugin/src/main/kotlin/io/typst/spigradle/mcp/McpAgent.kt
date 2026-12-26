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

import java.io.File

/**
 * The AI tools that [McpSetupTask] knows.
 */
enum class McpAgent(internal val configPath: String, private val homePaths: List<String>) {
    /**
     * Claude Code, which reads `.mcp.json`.
     */
    CLAUDE(".mcp.json", listOf(".claude", ".claude.json")),

    /**
     * Codex, which reads `.codex/config.toml`, but only if the user trusts the project.
     */
    CODEX(".codex/config.toml", listOf(".codex")),

    /**
     * Antigravity, which reads `.agents/mcp_config.json`.
     */
    ANTIGRAVITY(".agents/mcp_config.json", listOf(".gemini/config"));

    /**
     * The value of the option `--agent`.
     */
    internal val optionValue: String = name.lowercase()

    internal fun getConfigFile(rootDir: File): File = rootDir.resolve(configPath)

    /**
     * Whether it has been used on this computer. It may be uninstalled already.
     */
    internal fun isInHome(homeDir: File): Boolean = homePaths.any { homeDir.resolve(it).exists() }
}
