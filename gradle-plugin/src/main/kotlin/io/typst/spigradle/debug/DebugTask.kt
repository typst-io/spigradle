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

import io.typst.spigradle.Download
import io.typst.spigradle.asCamelCase
import io.typst.spigradle.propertyPlugin
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.logging.LogLevel
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Copy
import org.gradle.api.tasks.Delete
import org.gradle.api.tasks.TaskProvider
import org.gradle.kotlin.dsl.get
import org.gradle.plugins.ide.idea.model.IdeaModel
import org.jetbrains.gradle.ext.*
import java.io.File
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Quotes [xs] as a single word of a POSIX shell.
 *
 * Nothing is special inside single quotes except the single quote itself, which is written as `'\''`:
 * close the quote, an escaped quote, and reopen the quote.
 */
internal fun shellQuote(xs: String): String =
    "'" + xs.replace("'", "'\\''") + "'"

/**
 * Quotes [xs] as an AppleScript string literal, where only the backslash and the double quote are special.
 */
internal fun appleScriptQuote(xs: String): String =
    "\"" + xs.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

/**
 * The shell command running [scriptPath] in [workDir].
 */
private fun runScriptCommand(workDir: String, scriptPath: String): String =
    "cd ${shellQuote(workDir)} && ${shellQuote(scriptPath)}"

/**
 * Reads the output of [process] until it ends: the process would hang once the pipe is full if nobody read it.
 *
 * Only the beginning is kept, because a terminal may run as long as the server.
 */
internal class ProcessOutput(process: Process) {
    private val kept = StringBuffer()
    private val reader = thread(name = "spigradle-debug-output", isDaemon = true) {
        try {
            process.inputReader().use { input ->
                val buffer = CharArray(1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    kept.append(buffer, 0, count.coerceAtMost(MAX_LENGTH - kept.length))
                }
            }
        } catch (_: IOException) {
            // the process is killed
        }
    }

    /**
     * The output of the process that has exited. A child that is still running may hold the output open.
     */
    fun read(): String {
        reader.join(1000)
        return kept.toString()
    }

    companion object {
        private const val MAX_LENGTH = 8192
    }
}

internal object DebugTask {
    internal fun findAvailableTerminal(
        workDir: String,
        scriptPath: String,
        isAvailable: (String) -> Boolean = ::isCommandAvailable,
    ): List<String>? {
        val command = runScriptCommand(workDir, scriptPath)
        if (isAvailable("gnome-terminal")) {
            return listOf(
                "gnome-terminal", "--", "bash", "-c",
                "$command; exec bash"
            )
        }
        if (isAvailable("konsole")) {
            return listOf(
                "konsole", "--hold", "-e", "bash", "-c",
                command
            )
        }
        if (isAvailable("xfce4-terminal")) {
            // '-e' takes a single command line, which xfce4-terminal splits with the shell quoting rules
            return listOf(
                "xfce4-terminal", "--hold", "-e",
                "bash -c ${shellQuote(command)}"
            )
        }
        if (isAvailable("xterm")) {
            return listOf(
                "xterm", "-hold", "-e", "bash", "-c",
                command
            )
        }
        if (isAvailable("x-terminal-emulator")) {
            return listOf(
                "x-terminal-emulator", "-e", "bash", "-c",
                "$command; exec bash"
            )
        }

        return null
    }

    /**
     * The command running the starter script in a new window.
     *
     * The path of the script is relative to [workDir]: `start` runs it with `cmd /K`, which breaks an absolute path
     * having any of `&()^;,=`, even if it's quoted.
     */
    internal fun windowsTerminalCommand(title: String, workDir: String): List<String> =
        listOf("cmd", "/c", "start", "\"$title\"", "/D", "\"$workDir\"", ".\\starter.bat")

    internal fun macTerminalCommand(workDir: String, scriptPath: String): List<String> {
        val appleScript = """
            tell application "Terminal"
                do script ${appleScriptQuote(runScriptCommand(workDir, scriptPath))}
                activate
            end tell
        """.trimIndent()
        return listOf("osascript", "-e", appleScript)
    }

    internal fun backgroundCommand(workDir: String, scriptPath: String): List<String> =
        listOf(
            "/bin/sh", "-c",
            "cd ${shellQuote(workDir)} && nohup setsid ${shellQuote(scriptPath)} > /dev/null 2>&1 &"
        )

    internal fun isCommandAvailable(command: String): Boolean {
        return try {
            val process = ProcessBuilder("which", command)
                .redirectErrorStream(true)
                .start()
            process.waitFor() == 0
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Registers debug-related tasks and IntelliJ IDEA run configurations.
     *
     * **Important:** There is NO task named `paperRun`. The `paperRun { }` block in build files
     * is a configuration extension ([DebugExtension]). The task that starts the server is `run${PlatformName}`.
     *
     * ## Tasks Created
     *
     * - **`download${PlatformName}`** (optional) - [io.typst.spigradle.Download] or [Copy]
     *   - Downloads or copies the platform server JAR
     *
     * - **`copyArtifactJar`** - [Copy]
     *   - Copies your plugin JAR, and the other plugins of [DebugPluginConfigurations], to the debug server's plugins folder
     *
     * - **`clean${PlatformName}`** - [Delete]
     *   - Deletes the whole debug server, including its worlds, at `.gradle/spigradle-debug/${platform}`
     *
     * - **`cleanCache${PlatformName}`** - [Delete]
     *   - Cleans the global JAR cache at `$GRADLE_USER_HOME/spigradle-debug-jars/`
     *
     * - **`createJavaDebugScript`** - [CreateJavaDebugScriptTask]
     *   - Generates platform-specific starter scripts (starter.bat/starter)
     *
     * - **`prepare${PlatformName}`** - [Task]
     *   - A lifecycle task to prepare debugs
     *   - **Dependencies:** `download${PlatformName}`, `copyArtifactJar`, `createJavaDebugScript`
     *
     * - **`run${PlatformName}`** - [Task]
     *   - Starts the debug server, after the tasks above
     *   - **Dependencies:** `prepare${PlatformName}`
     *
     * ## IntelliJ IDEA Run Configurations
     *
     * Two run configurations are automatically created:
     *
     * ### 1. `Debug${ProjectName}` - Remote JVM Debug Configuration **Recommended**
     *
     * **Purpose:** Attach debugger to an already-running server (lightweight)
     *
     * **Recommended workflow:**
     * 1. Run the `run${PlatformName}` task in a terminal or IntelliJ's "Run Gradle Task" window
     * 2. Server starts in a new terminal window with remote debugging enabled (port 5005 by default)
     * 3. Click the "Debug" button on the `Debug${ProjectName}` configuration to attach the debugger
     *
     * **Type:** Remote JVM Debug (connects to existing process)
     *
     * **Advantages:**
     * - Keeps IntelliJ IDE lightweight (server runs in separate terminal)
     * - Clean separation between server process and IDE
     * - Server output visible in dedicated terminal
     *
     * **Configuration:**
     * - Transport: Socket
     * - Host: `localhost`
     * - Port: Value from `paperRun.jvmDebugPort` (default: 5005)
     *
     * ### 2. `Run${ProjectName}` - JarApplication Run Configuration
     *
     * **Purpose:** All-in-one server launch from IntelliJ (convenience over performance)
     *
     * **Usage:**
     * - Click the "Run" button to start the server normally
     * - Click the "Debug" button to start the server and attach debugger in one step
     *
     * **Type:** JarApplication (runs the server JAR directly from IntelliJ)
     *
     * **Note:** This makes IntelliJ heavier as it manages the server process directly.
     * Use this only when you want absolute convenience and don't mind the performance impact.
     *
     * **Configuration:**
     * - JAR Path: Downloaded server JAR
     * - Working Directory: Debug server directory
     * - JVM Args: Configured via `paperRun.jvmArgs`
     * - Program Args: Configured via `paperRun.programArgs`
     * - Before Run: Automatically executes download, copy, and script creation tasks
     *
     * @param project The Gradle project
     * @param ctx Debug registration context with platform-specific settings
     * @return TaskProvider for the main debug task
     */
    internal fun register(project: Project, ctx: DebugRegistrationContext): TaskProvider<Task> {
        val javaPlugin = project.propertyPlugin("java")
        val download = ctx.downloadTask ?: if (ctx.downloadURI.isNotEmpty()) {
            project.tasks.register(ctx.downloadTaskName, Download::class.java) {
                group = ctx.taskGroupName

                uri.set(URI.create(ctx.downloadURI))
                outputFile.set(ctx.getDownloadOutputFile(project))
            }
        } else null
        val copyArtifact = javaPlugin.flatMap {
            project.tasks.named("copyArtifactJar")
        }
        project.pluginManager.withPlugin("java") {
            project.tasks.register("copyArtifactJar", Copy::class.java) {
                group = ctx.taskGroupName
                description = "Copies the jars of the project and of the other plugins into the plugins folder of the debug server"
                // Gradle can't read what the plugins of a running server have locked, e.g. a database
                doNotTrackState("The server and its plugins also write into the output directory")

                // don't capture ctx, it holds task references that can't be stored in the configuration cache
                val jarFile = ctx.jarFile
                val pluginsDir = ctx.getDebugArtifactDir(project)
                from(jarFile)
                // a script shared by all of the projects may declare the project itself too
                val debugPlugins = (ctx.debugPlugins?.files ?: project.files()).minus(project.files(jarFile))
                from(debugPlugins) {
                    eachFile { name = findDebugPluginFileName(file) }
                }
                dependsOn(project.tasks.named("assemble"))
                into(pluginsDir)

                val eulaTxt = ctx.getPlatformDebugDir(project).file("eula.txt").asFile
                val eula = ctx.eula
                val misplacedProjects = ctx.debugPlugins?.misplacedProjects
                val runOnlyName = ctx.runOnlyConfigurationName
                doFirst {
                    val misplaced = misplacedProjects?.orNull.orEmpty()
                    if (misplaced.isNotEmpty()) {
                        logger.warn(
                            "[Spigradle] The debug server ignores the plugins in runtimeOnly, and shadowJar puts them into the jar " +
                                    "of this plugin. Use $runOnlyName instead for ${misplaced.joinToString()}."
                        )
                    }
                    checkPluginNames(listOf(jarFile.get().asFile) + debugPlugins)
                    if (eula != null && !isEulaAccepted(eulaTxt)) {
                        if (!eula.get()) {
                            throw GradleException("Please set 'eula.set(true)' in the debug extension!")
                        }
                        eulaTxt.parentFile.mkdirs()
                        eulaTxt.writeText("eula=true")
                    }
                }
                doLast {
                    for (name in listOf(jarFile.get().asFile.name) + debugPlugins.map { findDebugPluginFileName(it) }) {
                        deleteOtherJars(pluginsDir.resolve(name)) { jar, e ->
                            logger.warn("Couldn't delete $jar, which is the same plugin. Is the server running? $e")
                        }
                    }
                }
            }
        }
        val jar = ctx.getDownloadOutputFile(project)
        project.tasks.register(ctx.cleanTaskName, Delete::class.java) {
            group = ctx.taskGroupName
            description = "Deletes the whole debug server of the project, including its worlds: \$PROJECT_HOME/.gradle/spigradle-debug/\$platform"

            delete(ctx.getPlatformDebugDir(project))
        }
        project.tasks.register("cleanCache${ctx.platformName.asCamelCase(true)}", Delete::class.java) {
            group = ctx.taskGroupName
            description = "Clean the global cache of the project: \$GRADLE_USER_HOME/spigradle-debug-jars/\$platform"

            delete(ctx.getDownloadBaseDir(project))
        }
        project.pluginManager.withPlugin("java") {
            project.tasks.register("createJavaDebugScript", CreateJavaDebugScriptTask::class.java) {
                group = ctx.taskGroupName

                dir.set(ctx.getPlatformDebugDir(project))
                javaPath.set(ctx.javaExecutable.map { it.asFile.absolutePath })
                jvmArgs.set(ctx.jvmArgs)
                programArgs.set(ctx.programArgs)
                jarFile.set(jar.map { it.asFile.absolutePath })
            }
        }
        val createJavaDebugScriptTask = javaPlugin.flatMap { project.tasks.named("createJavaDebugScript") }
        val debugTasks = mutableListOf<Provider<out Task>>()
        if (download != null) {
            debugTasks += download
        }
        debugTasks += listOf(copyArtifact, createJavaDebugScriptTask) + ctx.extraTasks
        val prepareTask = project.tasks.register(ctx.prepareTaskName) {
            group = ctx.taskGroupName
            description = "A lifecycle task to prepare debugs"

            dependsOn(debugTasks)
        }
        project.rootProject.pluginManager.withPlugin("org.jetbrains.gradle.plugin.idea-ext") {
            val ideaModel = project.rootProject.extensions["idea"] as IdeaModel
            ideaModel.project.settings {
                runConfigurations {
                    // projects of the same name are in the same container, that of the root project
                    val nameSuffix = project.name.asCamelCase(true).let { name ->
                        // don't get the elements, that would configure the other project too early
                        if ("Debug$name" !in names && "Run$name" !in names) name
                        else "$name (${project.path})"
                    }
                    register("Debug$nameSuffix", Remote::class.java) {
                        transport = Remote.RemoteTransport.SOCKET
                        // the server listens only there
                        host = "localhost"
                        port = ctx.jvmDebugPort.get()
                    }
                    val runConfName = "Run$nameSuffix"
                    register(runConfName, JarApplication::class.java) {
                        val paperJarPath = jar.orNull?.asFile?.absolutePath
                        if (paperJarPath != null) {
                            jarPath = paperJarPath
                        } else {
                            project.logger.log(
                                LogLevel.WARN,
                                "[Spigradle] IDEA run configuration `${runConfName}` is missing the required setting '${ctx.extensionName}#version', so its `Path to JAR` field is not configured."
                            )
                        }
                        workingDirectory = ctx.getPlatformDebugDir(project).asFile.absolutePath
                        jvmArgs = ctx.jvmArgs.get().joinToString(" ")
                        programParameters = ctx.programArgs.get().joinToString(" ")
                        val altJrePath = ctx.javaExecutable.get().asFile.parentFile?.parentFile?.absolutePath
                        if (altJrePath != null) {
                            alternativeJrePath = altJrePath
                        }
                        beforeRun {
                            register(prepareTask.name, GradleTask::class.java) {
                                this.task = prepareTask.get()
                            }
                        }
                    }
                }
            }
        }
        return project.tasks.register(ctx.runTaskName) {
            group = ctx.taskGroupName
            description = "Starts the debug server with the plugin in a new terminal"
            val projectName = project.name
            val runConfigurationName = "Run${project.name.asCamelCase(true)}"
            val debugDirPath = ctx.getPlatformDebugDir(project).asFile.absolutePath
            dependsOn(prepareTask)

            doLast {
                val os = System.getProperty("os.name").lowercase()

                val cmds = if ("windows" in os) {
                    windowsTerminalCommand(projectName, debugDirPath)
                } else if ("mac" in os) {
                    val scriptPath = File(debugDirPath, "starter").absolutePath
                    macTerminalCommand(debugDirPath, scriptPath)
                } else {
                    emptyList()
                }
                var theCmds = cmds
                if (cmds.isEmpty()) {
                    val scriptPath = File(debugDirPath, "starter").absolutePath

                    val terminalCmd = findAvailableTerminal(debugDirPath, scriptPath)

                    if (terminalCmd != null) {
                        theCmds = terminalCmd
                    } else {
                        // nohup + setsid
                        theCmds = backgroundCommand(debugDirPath, scriptPath)
                        logger.log(
                            LogLevel.LIFECYCLE,
                            "No terminal emulator found. Server started in background. You could also use the IDEA run configuration `$runConfigurationName`."
                        )
                    }
                }

                val process = ProcessBuilder(theCmds)
                    .directory(File(debugDirPath))
                    .redirectErrorStream(true)
                    .start()

                val output = ProcessOutput(process)
                val exited = process.waitFor(3, TimeUnit.SECONDS)
                if (exited) {
                    val exitCode = process.exitValue()
                    if (exitCode != 0) {
                        throw GradleException("Process exit code: $exitCode\n${output.read()}".trimEnd())
                    }
                } else {
                    logger.log(LogLevel.LIFECYCLE, "Server launched successfully.")
                }
            }
        }
    }
}
