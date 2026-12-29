/*
 * Copyright (c) 2025 Spigradle contributors.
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

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFile
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission

/**
 * Quotes [xs] as a single argument of a Windows batch file.
 *
 * The argument is parsed twice: `cmd` expands `%` in a batch file, so it's written as `%%`, and the program
 * splits its command line with the Microsoft C runtime rules, where a backslash is literal unless it precedes
 * a double quote: `\"` is a literal quote and backslashes before a quote are doubled.
 *
 * `cmd` doesn't know `\"` and takes it as a closing quote, so what follows could run as another command, e.g. after `&`.
 * If there is a double quote in [xs], every character special to `cmd` is escaped with `^` instead, even the quotes.
 *
 * A line break ends the command and can't be escaped, so it's replaced with a space.
 */
internal fun batchQuote(xs: String): String {
    val quoted = StringBuilder("\"")
    var backslashes = 0
    for (c in xs.replace(LINE_BREAK, " ")) {
        if (c == '\\') {
            backslashes++
            continue
        }
        if (c == '"') {
            quoted.append("\\".repeat(backslashes * 2 + 1))
        } else {
            quoted.append("\\".repeat(backslashes))
        }
        quoted.append(c)
        backslashes = 0
    }
    // the closing quote follows, so the trailing backslashes have to be doubled
    quoted.append("\\".repeat(backslashes * 2)).append('"')
    val escaped = if ('"' in xs) quoted.replace(BATCH_SPECIAL_CHARACTER) { "^${it.value}" } else quoted.toString()
    return escaped.replace("%", "%%")
}

private val LINE_BREAK = Regex("\r\n|\r|\n")
private val BATCH_SPECIAL_CHARACTER = Regex("[\"&|<>()^]")

/**
 * Generates platform-specific starter scripts for running the debug server.
 *
 * This task creates two script files to launch the Paper/Spigot server JAR:
 * - `starter.bat` for Windows (batch script)
 * - `starter` for Unix-like systems (bash script with executable permissions)
 *
 * Both scripts are configured with the same Java executable path, JVM arguments,
 * JAR file path, and program arguments. The Unix script is automatically set with
 * executable permissions (755).
 *
 * **Generated scripts:**
 * - Windows: `{dir}/starter.bat` - Batch file that runs Java and pauses on completion
 * - Unix: `{dir}/starter` - Bash script with shebang `#!/usr/bin/env bash`
 *
 * **Script format:**
 * ```
 * {javaPath} {jvmArgs} -jar {jarFile} {programArgs}
 * ```
 * Each of them is quoted as a single argument, so it may contain spaces or quotes.
 *
 * This task is part of the debug system and is typically invoked by the main debug task.
 *
 * @see io.typst.spigradle.debug.DebugTask
 */
@DisableCachingByDefault(because = "It writes small scripts into the server directory, which has other files too")
abstract class CreateJavaDebugScriptTask : DefaultTask() {
    init {
        group = "spigradle debug"
        description = "Writes script files to run the server jar for Windows/Unix"
    }

    /**
     * The output directory where the starter scripts will be created.
     *
     * Typically points to the debug folder (e.g., `.gradle/spigradle-debug/paper/`).
     */
    // not an output: Gradle would read the whole server, and fail at the files that the running one has locked
    @get:Internal
    abstract val dir: DirectoryProperty

    /**
     * `starter.bat` in [dir], for Windows.
     */
    @get:OutputFile
    val batchScript: Provider<RegularFile>
        get() = dir.file("starter.bat")

    /**
     * `starter` in [dir], for Unix-like systems.
     */
    @get:OutputFile
    val shellScript: Provider<RegularFile>
        get() = dir.file("starter")

    /**
     * The path to the Java executable to use for running the server.
     *
     * This should be the full path to the `java` binary from the configured JVM toolchain.
     */
    @get:Input
    abstract val javaPath: Property<String>

    /**
     * JVM arguments to pass to the Java process.
     *
     * Common examples include:
     * - `-Xmx2G` (max heap size)
     * - `-Xms1G` (initial heap size)
     * - `-agentlib:jdwp=...` (debug agent configuration)
     */
    @get:Input
    abstract val jvmArgs: ListProperty<String>

    /**
     * Program arguments to pass to the server JAR.
     *
     * These are arguments specific to the Paper/Spigot server (e.g., `--nogui`, `--world world_name`).
     */
    @get:Input
    abstract val programArgs: ListProperty<String>

    /**
     * The path to the server JAR file to execute.
     *
     * Typically points to the downloaded Paper/Spigot JAR in the global cache.
     */
    @get:Input
    abstract val jarFile: Property<String>

    @TaskAction
    fun create() {
        val command = listOf(javaPath.get()) + jvmArgs.get() + listOf("-jar", jarFile.get()) + programArgs.get()

        val batFile = batchScript.get().asFile
        if (command.any { LINE_BREAK in it }) {
            logger.warn("A batch file can't have a line break in an argument, so ${batFile.name} has a space instead")
        }
        // cmd reads a batch file with CRLF reliably
        batFile.writeText(
            listOf(
                "@echo off",
                // the script is written in UTF-8, but cmd reads it with the code page of the console
                "chcp 65001 >nul",
                command.joinToString(" ") { batchQuote(it) },
                "pause",
            ).joinToString("\r\n", postfix = "\r\n")
        )
        val shFile = shellScript.get().asFile
        shFile.writeText(
            listOf(
                "#!/usr/bin/env bash",
                command.joinToString(" ") { shellQuote(it) },
            ).joinToString("\n", postfix = "\n")
        )
        try {
            Files.setPosixFilePermissions(
                shFile.toPath(),
                setOf(
                    PosixFilePermission.OWNER_EXECUTE,
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.GROUP_EXECUTE,
                    PosixFilePermission.GROUP_READ,
                    PosixFilePermission.OTHERS_EXECUTE,
                    PosixFilePermission.OTHERS_READ,
                )
            )
        } catch (_: UnsupportedOperationException) {
            // the file system doesn't support POSIX permissions, e.g. Windows, which doesn't need the executable bit
        }
    }
}
