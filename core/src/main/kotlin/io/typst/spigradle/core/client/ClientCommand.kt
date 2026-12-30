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
import java.nio.charset.Charset

/**
 * The command that starts the client.
 */
object ClientCommand {
    /**
     * Lets scenario-paper and scenario-fabric compile the code of a scenario in a tenth of the time, see `Javac` in
     * scenario-bridge. They also work without it.
     */
    const val FAST_COMPILER_OPTION: String = "--add-exports=jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED"

    /**
     * The arguments of `java`. [extraJvmArgs] come after the defaults, so they win.
     *
     * @param mod the jar of scenario-fabric, or null to start without it
     * @param hidden whether to run without showing the window, which only [mod] can do
     */
    fun createArgs(
        launch: ClientLaunch,
        version: String,
        gameDir: File,
        mod: File?,
        extraJvmArgs: List<String>,
        hidden: Boolean,
    ): List<String> {
        val nativesDir = gameDir.resolve("natives").absolutePath
        val placeholders = mapOf(
            "natives_directory" to nativesDir,
            "launcher_name" to "spigradle",
            "launcher_version" to "1",
        )
        val versionArgs = launch.jvmArgs.map { arg ->
            placeholders.entries.fold(arg) { xs, (key, value) -> xs.replace("\${$key}", value) }
        }
        return buildList {
            if (hidden) {
                // scenario-fabric reads it
                add("-Dscenario.hidden=true")
            }
            if (mod != null) {
                add(FAST_COMPILER_OPTION)
            }
            addAll(versionArgs)
            add("-Xmx2G")
            if (hidden) {
                // starts faster with a third of the CPU time, which the debug server needs at the same moment. But it draws many
                // entities at 20 frames a second instead of 100, and a scenario waits for the frames of a window that is shown
                add("-XX:TieredStopAtLevel=1")
            }
            addAll(
                listOf(
                    "-Dfabric.addMods=${(launch.mods + listOfNotNull(mod?.absolutePath)).joinToString(File.pathSeparator)}",
                    // Gradle reads the output of the game in UTF-8
                    "-Dstdout.encoding=UTF-8",
                    "-Dstderr.encoding=UTF-8",
                )
            )
            addAll(DevAuth.createJvmArgs())
            addAll(extraJvmArgs)
            addAll(
                listOf(
                    "-cp", launch.classpath.joinToString(File.pathSeparator),
                    launch.mainClass,
                    "--version", version,
                    "--gameDir", gameDir.absolutePath,
                    "--assetsDir", launch.assetsDir,
                    "--assetIndex", launch.assetIndex,
                    // DevAuth replaces them after it signs in
                    "--username", "Player",
                    "--accessToken", "0",
                )
            )
        }
    }

    /**
     * The environment variables to start the client with, which mute it if it's [hidden].
     */
    fun createEnvironment(hidden: Boolean): Map<String, String> =
        if (!hidden) emptyMap() else mapOf(
            // OpenAL Soft, which the game plays sounds with
            "ALSOFT_DRIVERS" to "null",
            // SDL, which the game uses since 26.3, takes the focus on older versions of macOS otherwise
            "SDL_MAC_BACKGROUND_APP" to "1",
        )

    /**
     * Writes [args] to [file] for `java @file`, since the classpath is too long for a command line on Windows.
     *
     * @return whether `java` can read all of them, see [launcherCharset]
     */
    fun writeArgsFile(file: File, args: List<String>): Boolean {
        val charset = launcherCharset()
        file.writeText(args.joinToString("\n") { quoteJavaArg(it) }, charset)
        return args.all { charset.newEncoder().canEncode(it) }
    }

    /**
     * Quotes [xs] for an [argument file](https://docs.oracle.com/en/java/javase/21/docs/specs/man/java.html#java-command-line-argument-files)
     * of `java`.
     */
    internal fun quoteJavaArg(xs: String): String =
        "\"" + xs.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r") + "\""

    /**
     * The launcher reads argument files with the code page of the system, not in UTF-8.
     */
    fun launcherCharset(): Charset =
        System.getProperty("native.encoding")?.let { Charset.forName(it) } ?: Charsets.UTF_8
}
