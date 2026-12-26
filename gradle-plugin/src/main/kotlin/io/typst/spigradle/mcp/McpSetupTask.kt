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

import io.typst.spigradle.client.ClientTask
import io.typst.spigradle.debug.DebugRegistrationContext
import io.typst.spigradle.replaceFileIfChanged
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.UntrackedTask
import org.gradle.api.tasks.options.Option
import java.io.File
import java.io.IOException
import java.nio.file.Files

/**
 * Lets an AI tool, such as Claude Code, Codex and Antigravity, control the debug server and the client with
 * [MCP](https://modelcontextprotocol.io).
 *
 * - Puts the plugin `paper-mcp.jar` into the debug server.
 * - Writes the MCP server, and what it tells the AI about the project, into [mcpDir].
 * - Registers the MCP server in the file that the AI tool reads. Everything else in the file is kept.
 *
 * The files are, the first that applies:
 * 1. The ones chosen with `--agent` or [configFiles], and the ones that it's already registered in
 * 2. The ones that it's already registered in
 * 3. The one that the project has, of the files of the known [AI tools][McpAgent]
 * 4. The one of the only AI tool that has been used on this computer
 * 5. `.mcp.json`, if no AI tool is found
 *
 * If several are found in 3 or 4, it fails without changing anything, and the user has to choose with `--agent`.
 *
 * It only sets them up, so run it once, and again after updating Spigradle or cleaning the debug server.
 * Then start the debug server with `debug${ProjectName}`, and the client with `runClient`.
 *
 * **Important:** The plugin runs any command and code for whoever can read the directory of the project.
 * Never put it into another server.
 *
 * **Example:**
 * ```kotlin
 * tasks.setupMcp {
 *     configFiles.from(rootProject.file(".cursor/mcp.json"))
 * }
 * ```
 */
@UntrackedTask(because = "People and other programs also change the files")
abstract class McpSetupTask : DefaultTask() {
    init {
        description = "Sets up MCP, which lets an AI tool control the debug server and the client"
    }

    /**
     * The AI tools to register the MCP server for. It takes precedence over [configFiles].
     *
     * **Example:** `./gradlew setupMcp --agent=claude --agent=codex`
     */
    @get:Input
    @get:Option(
        option = "agent",
        description = "The AI tool to set up: claude, codex or antigravity (can be used multiple times to specify multiple tools)."
    )
    abstract val agents: ListProperty<McpAgent>

    /**
     * The files to register the MCP server in, for the AI tools that `--agent` doesn't know.
     *
     * A `.toml` file has the servers in `mcp_servers` like the one of Codex, and any other is a JSON file that has them in
     * `mcpServers`. The paths are absolute, except in `.mcp.json` of the root project, which can be shared with others.
     *
     * **Default:** empty, the files are found automatically
     */
    // not an output: Gradle creates the directories of outputs, and what is found would depend on the last build
    @get:Internal
    abstract val configFiles: ConfigurableFileCollection

    /**
     * The directory for the MCP server.
     */
    @get:OutputDirectory
    abstract val mcpDir: DirectoryProperty

    /**
     * The directory of the debug server, where the MCP server finds it.
     */
    @get:Internal
    abstract val serverDir: DirectoryProperty

    /**
     * The directory of the client, where the MCP server finds it.
     */
    @get:Internal
    abstract val clientDir: DirectoryProperty

    /**
     * The file to write the plugin for the debug server to.
     */
    @get:OutputFile
    abstract val pluginFile: RegularFileProperty

    /**
     * The directory of the root project, which the paths in the default file are relative to.
     */
    @get:Internal
    abstract val rootDir: DirectoryProperty

    /**
     * The home directory of the user, which the AI tools are looked for in.
     */
    @get:Internal
    abstract val homeDir: DirectoryProperty

    /**
     * The name to tell the MCP server apart from the ones of the other projects.
     */
    @get:Internal
    abstract val projectName: Property<String>

    /**
     * The path of the task that starts the debug server.
     */
    @get:Internal
    abstract val debugTaskPath: Property<String>

    /**
     * The path of the task that starts the client.
     */
    @get:Internal
    abstract val clientTaskPath: Property<String>

    @TaskAction
    fun setup() {
        val dir = mcpDir.get().asFile
        val serverJar = dir.resolve("mcp-server-${McpJar.VERSION}.jar")
        val instructions = dir.resolve("instructions.md")
        // it fails if a file is broken, or if the user has to choose: nothing is changed before that
        val registrations = prepareRegistrations(serverJar, instructions)

        // the debug server may be using it: fail before anything else is changed
        write(McpJar.PAPER_MCP, pluginFile.get().asFile)
        val isUpdated = write(McpJar.MCP_SERVER, serverJar)
        val isTold = replaceFileIfChanged(instructions.toPath(), createInstructions().toByteArray())
        val changed = registrations.filter { it.write() }
        // not before the files have the path of the new one
        dir.listFiles { file -> file != serverJar && OLD_SERVER.matches(file.name) }.orEmpty().forEach {
            // it fails on Windows if the AI tool still runs it, the next run deletes it
            it.delete()
        }

        logger.lifecycle("Next steps:")
        if (isUpdated || isTold || changed.isNotEmpty()) {
            logger.lifecycle("- Restart the AI tool, and allow it to use the MCP server")
        }
        for (file in changed.map { it.file }) {
            if (file == McpAgent.CODEX.getConfigFile(rootDir.get().asFile)) {
                logger.lifecycle("- Trust the project in Codex, it doesn't read ${display(file)} otherwise")
            }
            if (!isShareable(file)) {
                logger.lifecycle("- Don't commit ${display(file)}, its paths are only valid on this computer")
            }
        }
        logger.lifecycle("- Start the debug server, or restart it if it's running: ./gradlew ${debugTaskPath.get()}")
        logger.lifecycle("- Start the client: ./gradlew ${clientTaskPath.get()}")
        logger.lifecycle(
            "The plugin gives full control of the debug server to whoever can read ${display(serverDir.get().asFile)}: " +
                    "never use it on another server."
        )
    }

    /**
     * @return whether the file is changed
     */
    private fun write(jar: McpJar, target: File): Boolean {
        val isWritten = jar.writeTo(target)
        if (isWritten) {
            logger.lifecycle("Wrote ${display(target)}")
        }
        return isWritten
    }

    /**
     * What the MCP server can't know, since it doesn't need Spigradle.
     */
    private fun createInstructions(): String = """
        In this project:

        - `./gradlew ${debugTaskPath.get()}` builds the plugin and starts the server.
        - `./gradlew ${clientTaskPath.get()} --hidden` runs until the client is closed, so run it in the background. It joins the server by itself. Leave out `--hidden` only if the user wants to see the window.
        - If the client doesn't start, it may be waiting for the user to sign in: give them the URL in its `logs`.
    """.trimIndent() + "\n"

    /**
     * What the files will be, none of them is changed yet.
     */
    private fun prepareRegistrations(serverJar: File, instructions: File): List<Registration> {
        val root = rootDir.get().asFile
        val chosen = agents.get().map { it.getConfigFile(root) }.ifEmpty { configFiles.files }.toSet()
        val registered = (McpAgent.entries.map { it.getConfigFile(root) } + configFiles.files).filterTo(mutableSetOf()) { file ->
            val server = createServer(file, serverJar, instructions)
            file.isFile && readConfig(file) { findName(it, server) != null }
        }
        val targets = McpTargets.find(chosen, registered, root, homeDir.get().asFile)
        targets.reason?.let { logger.lifecycle(it) }
        return targets.files.map { file ->
            val server = createServer(file, serverJar, instructions)
            readConfig(file) { Registration(file, it, register(it, server)) }
        }
    }

    private fun createServer(configFile: File, serverJar: File, instructions: File): McpServer {
        val root = rootDir.get().asFile
        fun pathOf(target: File) = if (isShareable(configFile)) {
            // Claude Code expands it, and requires the default value
            "\${CLAUDE_PROJECT_DIR:-.}/${target.relativeTo(root).invariantSeparatorsPath}"
        } else {
            // Antigravity runs the server in the directory that it was started in, which may be a subdirectory
            target.invariantSeparatorsPath
        }
        val options = mapOf(
            "--server" to pathOf(serverDir.get().asFile),
            "--client" to pathOf(clientDir.get().asFile),
            "--instructions" to pathOf(instructions),
        )
        return McpServer(pathOf(serverJar), options, projectName.get())
    }

    private fun isShareable(configFile: File): Boolean = configFile == McpAgent.CLAUDE.getConfigFile(rootDir.get().asFile)

    /**
     * @param block gets the content of [file], which is empty if it doesn't exist
     */
    private fun <T> readConfig(file: File, block: McpConfigFormat.(String) -> T): T {
        val format = McpConfigFormat.of(file)
        return try {
            // unlike readText, it fails if the file isn't in UTF-8 instead of damaging it
            format.block(if (file.isFile) Files.readString(file.toPath()) else "")
        } catch (e: IOException) {
            throw GradleException("$file isn't valid ${format.displayName} in UTF-8, fix it first: ${e.message ?: e}", e)
        } catch (e: McpConfigEditException) {
            throw GradleException("Couldn't change $file: ${e.message}", e)
        }
    }

    private inner class Registration(val file: File, private val before: String, private val config: McpConfig) {
        /**
         * @return whether the file is changed
         */
        fun write(): Boolean {
            if (config.text == before) {
                logger.lifecycle("The MCP server '${config.serverName}' is already registered in ${display(file)}")
                return false
            }
            file.parentFile.mkdirs()
            file.writeText(config.text)
            logger.lifecycle("Registered the MCP server '${config.serverName}' in ${display(file)}")
            return true
        }
    }

    private fun display(file: File): String {
        val root = rootDir.get().asFile
        return if (file.startsWith(root)) file.relativeTo(root).path else file.path
    }

    companion object {
        const val TASK_NAME: String = "setupMcp"
        private val OLD_SERVER = Regex("mcp-server-.*\\.jar")

        /**
         * @param debugCtx the context which the debug tasks are registered with
         */
        internal fun register(project: Project, debugCtx: DebugRegistrationContext) {
            val debugTaskName = debugCtx.getRunDebugTaskName(project)
            val configLock = project.gradle.sharedServices.registerIfAbsent("spigradleMcpConfig", McpConfigLock::class.java) {
                maxParallelUsages.set(1)
            }
            val setupMcp = project.tasks.register(TASK_NAME, McpSetupTask::class.java) {
                group = debugCtx.taskGroupName

                rootDir.set(project.rootDir)
                homeDir.fileProvider(project.providers.systemProperty("user.home").map { File(it) })
                usesService(configLock)
                mcpDir.set(debugCtx.getMcpDir(project))
                serverDir.set(debugCtx.getPlatformDebugDir(project))
                clientDir.set(ClientTask.getGameDir(project))
                pluginFile.set(debugCtx.getDebugArtifactDir(project).resolve("paper-mcp.jar"))
                projectName.set(project.name)
                debugTaskPath.set(project.absoluteProjectPath(debugTaskName).removePrefix(":"))
                clientTaskPath.set(project.absoluteProjectPath(ClientTask.RUN_TASK_NAME).removePrefix(":"))
            }
            // the debug tasks don't need it, but the server has to start with the plugin if both are requested
            val debugTaskNames = setOf(debugTaskName, "copyArtifactJar", "preparePluginDependencies")
            project.tasks.matching { it.name in debugTaskNames }.configureEach {
                mustRunAfter(setupMcp)
            }
        }
    }
}

/**
 * The projects of a build share the files that the MCP servers are registered in, so only one can change them at once.
 */
internal abstract class McpConfigLock : BuildService<BuildServiceParameters.None>
