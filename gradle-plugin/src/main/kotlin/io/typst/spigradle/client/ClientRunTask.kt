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

package io.typst.spigradle.client

import io.typst.spigradle.scenario.ScenarioJar
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.options.Option
import org.gradle.process.ExecOperations
import org.gradle.work.DisableCachingByDefault
import java.io.File
import java.io.IOException
import java.nio.charset.Charset
import javax.inject.Inject
import kotlin.concurrent.thread

/**
 * Runs the Minecraft client, 26.1 or higher.
 *
 * The task runs until the game is closed; cancelling the build closes the game.
 * It only runs the client: start the debug server with `debug${ProjectName}`, before or after the client.
 *
 * If Spigradle contains the mod `scenario-fabric`, the client joins the server as soon as both are ready, and joins it again
 * when the server is restarted. Otherwise, the player has to join it in the game.
 * An AI can control the client after [setupScenario][io.typst.spigradle.scenario.ScenarioSetupTask] is run once.
 *
 * The client signs in to a Microsoft account with [DevAuth](https://github.com/DJtheRedstoner/DevAuth):
 * open the URL it prints on the first run. The tokens are kept in `~/.devauth`,
 * or `~/.config/devauth` on Linux.
 *
 * Use `--hidden` or `--no-hidden` to override [ClientExtension.hidden] for a run.
 *
 * @see ClientExtension
 */
@DisableCachingByDefault(because = "It runs the game")
abstract class ClientRunTask @Inject constructor(private val execOperations: ExecOperations) : DefaultTask() {
    init {
        description = "Runs the Minecraft client"
    }

    /**
     * The file written by [ClientDownloadTask].
     */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val launchFile: RegularFileProperty

    /**
     * The path to the Java executable to run the client with.
     */
    @get:Input
    abstract val javaPath: Property<String>

    @get:Input
    abstract val version: Property<String>

    @get:Input
    abstract val jvmArgs: ListProperty<String>

    /**
     * Whether to run without showing the window and without sound.
     */
    @get:Input
    @get:Option(option = "hidden", description = "Runs the client without showing its window")
    abstract val hidden: Property<Boolean>

    /**
     * The game directory of the client.
     */
    @get:Internal
    abstract val gameDir: DirectoryProperty

    /**
     * The directory to put the mod into.
     */
    @get:Internal
    abstract val modDir: DirectoryProperty

    /**
     * The directory of the debug server, to find its address.
     */
    @get:Internal
    abstract val serverDir: DirectoryProperty

    /**
     * The program arguments of the debug server, to find its address.
     */
    @get:Internal
    abstract val serverProgramArgs: ListProperty<String>

    @TaskAction
    fun run() {
        val dir = gameDir.get().asFile
        ClientBridge.find(dir)?.let {
            throw GradleException("The client is already running (pid ${it.pid}), close it first.")
        }
        val launch = ClientLaunch.parse(launchFile.get().asFile.readText())
        val server = DebugServerAddress.find(serverDir.get().asFile, serverProgramArgs.get())
        ClientGameDir(dir).prepare()
        val mod = modDir.get().asFile.resolve("scenario-fabric.jar").takeIf { ScenarioJar.MOD.isBundled }
        if (mod != null) {
            ScenarioJar.MOD.writeTo(mod)
        } else {
            if (hidden.get()) {
                throw GradleException("This build of Spigradle doesn't contain scenario-fabric, which hides the window.")
            }
            logger.lifecycle("Join the debug server in the game: $server")
        }
        val hiddenArgs = if (hidden.get()) listOf("-Dscenario.hidden=true") else emptyList()

        // the classpath is too long for a command line on Windows
        val argsFile = dir.resolve("client.args")
        val args = hiddenArgs + createArgs(launch, version.get(), dir, mod, jvmArgs.get())
        val charset = launcherCharset()
        if (!args.all { charset.newEncoder().canEncode(it) }) {
            logger.warn(
                "The client may not start: Java reads its arguments in $charset on this system, which lacks some " +
                        "characters in the path of the project, the path of the Gradle user home or client.jvmArgs."
            )
        }
        argsFile.writeText(args.joinToString("\n") { quoteJavaArg(it) }, charset)

        // only the mod can join the server
        val joiner = if (mod != null) thread(name = "spigradle-client-join", isDaemon = true) {
            try {
                keepJoined(dir, server)
            } catch (_: InterruptedException) {
                // the game is closed
            }
        } else null
        try {
            execOperations.exec {
                workingDir = dir
                commandLine(javaPath.get(), "@${argsFile.absolutePath}")
                if (hidden.get()) {
                    // OpenAL Soft, which the game plays sounds with
                    environment("ALSOFT_DRIVERS", "null")
                    // SDL, which the game uses since 26.3, takes the focus on older versions of macOS otherwise
                    environment("SDL_MAC_BACKGROUND_APP", "1")
                }
            }
        } finally {
            joiner?.interrupt()
        }
    }

    /**
     * Joins [server] once both the game and the server are ready, and again whenever the server is restarted.
     */
    private fun keepJoined(gameDir: File, server: DebugServerAddress) {
        val joiner = ServerJoiner(server.toString(), server::isListening, server::isReady)
        while (true) {
            val bridge = ClientBridge.find(gameDir)
            val inWorld = try {
                bridge != null && joiner.update(bridge::call) {
                    logger.lifecycle("Joining the debug server: $server")
                }
            } catch (_: IOException) {
                false // the game is starting or stopping
            }
            Thread.sleep(if (inWorld) 1000 else 250)
        }
    }

    companion object {
        internal fun createArgs(
            launch: ClientLaunch,
            version: String,
            gameDir: File,
            mod: File?,
            extraJvmArgs: List<String>,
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
                addAll(versionArgs)
                addAll(
                    listOf(
                        "-Xmx2G",
                        // starts faster with a third of the CPU time, which the debug server needs at the same moment
                        "-XX:TieredStopAtLevel=1",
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
         * Quotes [xs] for an [argument file](https://docs.oracle.com/en/java/javase/21/docs/specs/man/java.html#java-command-line-argument-files)
         * of `java`.
         */
        internal fun quoteJavaArg(xs: String): String =
            "\"" + xs.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r") + "\""

        /**
         * The launcher reads argument files with the code page of the system, not in UTF-8.
         */
        internal fun launcherCharset(): Charset =
            System.getProperty("native.encoding")?.let { Charset.forName(it) } ?: Charsets.UTF_8
    }
}
