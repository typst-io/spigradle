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
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.UntrackedTask
import java.io.File
import java.io.IOException
import java.nio.file.Files

/**
 * Lets an AI tool, such as Claude Code, control the debug server and the client with
 * [MCP](https://modelcontextprotocol.io).
 *
 * - Puts the plugin `paper-mcp.jar` into the debug server.
 * - Writes the MCP server, and what it tells the AI about the project, into [mcpDir].
 * - Registers the MCP server in [configFile]. Everything else in the file is kept.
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
 *     configFile = rootProject.file(".cursor/mcp.json")
 * }
 * ```
 */
@UntrackedTask(because = "People and other programs also change the files")
abstract class McpSetupTask : DefaultTask() {
    init {
        description = "Sets up MCP, which lets an AI tool control the debug server and the client"
    }

    /**
     * The JSON file to register the MCP server in, in the property `mcpServers`.
     *
     * The paths are relative only in the default file, so that it can be shared with others.
     *
     * **Default:** `.mcp.json` of the root project, which Claude Code reads
     */
    // Gradle doesn't run the tasks with the same output at once: the projects of a build share the file
    @get:OutputFile
    abstract val configFile: RegularFileProperty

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
        // the debug server may be using it: fail before anything is changed
        write(McpJar.PAPER_MCP, pluginFile.get().asFile)
        val isUpdated = write(McpJar.MCP_SERVER, serverJar)
        dir.listFiles { file -> file != serverJar && OLD_SERVER.matches(file.name) }.orEmpty().forEach {
            // it fails on Windows if the AI tool still runs it, the next run deletes it
            it.delete()
        }

        val instructions = dir.resolve("instructions.md")
        val isTold = replaceFileIfChanged(instructions.toPath(), createInstructions().toByteArray())
        val isRegistered = register(serverJar, instructions)
        logger.lifecycle("Next steps:")
        if (isUpdated || isTold || isRegistered) {
            logger.lifecycle("- Restart the AI tool, and allow it to use the MCP server")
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
     * @return whether the file is changed
     */
    private fun register(serverJar: File, instructions: File): Boolean {
        val file = configFile.get().asFile
        val root = rootDir.get().asFile
        fun pathOf(target: File) = if (file == root.resolve(DEFAULT_CONFIG_FILE)) {
            // Claude Code expands it, and requires the default value
            "\${CLAUDE_PROJECT_DIR:-.}/${target.relativeTo(root).invariantSeparatorsPath}"
        } else {
            target.invariantSeparatorsPath
        }
        val options = mapOf(
            "--server" to pathOf(serverDir.get().asFile),
            "--client" to pathOf(clientDir.get().asFile),
            "--instructions" to pathOf(instructions),
        )
        val before: String
        val config = try {
            // unlike readText, it fails if the file isn't in UTF-8 instead of damaging it
            before = if (file.isFile) Files.readString(file.toPath()) else ""
            McpConfig.register(before, pathOf(serverJar), options, projectName.get())
        } catch (e: IOException) {
            throw GradleException("$file isn't valid JSON in UTF-8, fix it first: ${e.message ?: e}", e)
        }
        if (config.text == before) {
            logger.lifecycle("The MCP server '${config.serverName}' is already registered in ${display(file)}")
            return false
        }
        file.parentFile.mkdirs()
        file.writeText(config.text)
        logger.lifecycle("Registered the MCP server '${config.serverName}' in ${display(file)}")
        return true
    }

    private fun display(file: File): String {
        val root = rootDir.get().asFile
        return if (file.startsWith(root)) file.relativeTo(root).path else file.path
    }

    companion object {
        const val TASK_NAME: String = "setupMcp"
        private const val DEFAULT_CONFIG_FILE = ".mcp.json"
        private val OLD_SERVER = Regex("mcp-server-.*\\.jar")

        /**
         * @param debugCtx the context which the debug tasks are registered with
         */
        internal fun register(project: Project, debugCtx: DebugRegistrationContext) {
            val debugTaskName = debugCtx.getRunDebugTaskName(project)
            val setupMcp = project.tasks.register(TASK_NAME, McpSetupTask::class.java) {
                group = debugCtx.taskGroupName

                rootDir.set(project.rootDir)
                configFile.convention(rootDir.file(DEFAULT_CONFIG_FILE))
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
