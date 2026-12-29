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

import java.io.File

/**
 * [DevAuth](https://github.com/DJtheRedstoner/DevAuth), the mod that signs in to a Microsoft account.
 */
internal object DevAuth {
    /**
     * The account that the configuration written by DevAuth on its first run has.
     */
    private const val INITIAL_ACCOUNT = "main"

    /**
     * The JVM arguments to enable DevAuth.
     *
     * DevAuth stops the game if no account is selected, and it doesn't select one by itself on the first run.
     * The account that the user selected in [configFile] is respected.
     */
    fun createJvmArgs(configFile: File = findConfigFile()): List<String> {
        val hasDefaultAccount = configFile.isFile &&
                configFile.readLines().any { it.substringBefore("=").trim() == "defaultAccount" }
        return listOf("-Ddevauth.enabled=true") +
                if (hasDefaultAccount) emptyList() else listOf("-Ddevauth.account=$INITIAL_ACCOUNT")
    }

    private fun findConfigFile(): File {
        val home = File(System.getProperty("user.home"))
        val dir = if (ClientOs.current().name == "linux") {
            val configHome = System.getenv("XDG_CONFIG_HOME")?.takeIf { it.isNotEmpty() }
            (configHome?.let { File(it) } ?: home.resolve(".config")).resolve("devauth")
        } else {
            home.resolve(".devauth")
        }
        return dir.resolve("config.toml")
    }
}
