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

import io.typst.spigradle.client.ClientTask
import io.typst.spigradle.debug.DebugRegistrationContext
import io.typst.spigradle.core.replaceFileIfChanged
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.UntrackedTask
import org.gradle.api.tasks.options.Option
import org.gradle.process.ExecOperations
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.util.zip.ZipFile
import javax.inject.Inject

/**
 * Lets an AI tool, such as Claude Code, Codex and Antigravity, test the plugin by playing it: the AI writes scenarios in
 * Java, which play on the debug server with the client. People and CI can run the scenarios too.
 *
 * - Puts the plugin `scenario-paper.jar` into the debug server.
 * - Writes the SDK that runs the scenarios into [sdkDir].
 * - Installs the skill, which tells the AI how to use the SDK, into the root project for the AI tools that have been used
 *   on this computer, or for the ones chosen with `--agent`.
 *
 * It only sets them up, so run it once, and again after updating Spigradle or cleaning the debug server.
 * Then start the debug server with `debug${ProjectName}`, and the client with `runClient`.
 *
 * The scenarios need `java` 25 or higher in `PATH`.
 *
 * **Important:** The plugin runs any command and code for whoever can read the directory of the project.
 * Never put it into another server.
 */
@UntrackedTask(because = "Other programs also use the files")
abstract class ScenarioSetupTask @Inject constructor(private val execOperations: ExecOperations) : DefaultTask() {
    init {
        description = "Sets up scenarios, which let an AI tool test the plugin on the debug server with the client"
    }

    /**
     * The AI tools to install the skill for.
     *
     * **Default:** the ones that have been used on this computer, or Claude Code if there is none
     *
     * **Example:** `./gradlew setupScenario --agent=claude --agent=codex`
     */
    @get:Input
    @get:Option(
        option = "agent",
        description = "The AI tool to set up: claude, codex or antigravity (can be used multiple times to specify multiple tools)."
    )
    abstract val agents: ListProperty<AiTool>

    /**
     * The directory for the SDK, `.gradle/scenario` in [projectDir].
     */
    @get:OutputDirectory
    abstract val sdkDir: DirectoryProperty

    /**
     * The file to write the plugin for the debug server to.
     */
    @get:OutputFile
    abstract val pluginFile: RegularFileProperty

    /**
     * The directory of the root project, which the skill is installed in: an AI tool is started there.
     */
    @get:Internal
    abstract val rootDir: DirectoryProperty

    /**
     * The directory of the project, which the scenarios run in.
     */
    @get:Internal
    abstract val projectDir: DirectoryProperty

    /**
     * The home directory of the user, which the AI tools are looked for in.
     */
    @get:Internal
    abstract val homeDir: DirectoryProperty

    /**
     * The name of the skill, which each project of the build has its own of.
     */
    @get:Internal
    abstract val skillName: Property<String>

    /**
     * The name of the task that starts the debug server.
     */
    @get:Internal
    abstract val debugTaskName: Property<String>

    @TaskAction
    fun setup() {
        val dir = sdkDir.get().asFile
        // the debug server may be using it: fail before anything else is changed
        write(ScenarioJar.PLUGIN, pluginFile.get().asFile)
        val sdk = dir.resolve("sdk.jar")
        write(ScenarioJar.SDK, sdk)
        writeOptions(dir)
        val skill = createSkill(sdk).toByteArray()
        val skillFiles = AiTool.find(agents.get(), homeDir.get().asFile)
            .map { rootDir.get().asFile.resolve("${it.skillsPath}/${skillName.get()}/SKILL.md") }.distinct()
        val changed = skillFiles.filter { replaceFileIfChanged(it.toPath(), skill) }
        changed.forEach { logger.lifecycle("Wrote ${display(it)}") }

        logger.lifecycle("Next steps:")
        if (changed.isNotEmpty()) {
            logger.lifecycle("- Restart the AI tool if it doesn't know the skill '${skillName.get()}' yet")
        }
        val gradlew = "cd ${projectPath()} && ${gradlew()}".takeIf { isSubproject() } ?: gradlew()
        logger.lifecycle("- Start the debug server, or restart it if it's running: $gradlew ${debugTaskName.get()}")
        logger.lifecycle("- Start the client: $gradlew ${ClientTask.RUN_TASK_NAME}")
        logger.lifecycle(
            "The plugin gives full control of the debug server to whoever can read " +
                    "${display(pluginFile.get().asFile.parentFile.parentFile)}: never use it on another server."
        )
    }

    private fun write(jar: ScenarioJar, target: File) {
        if (jar.writeTo(target)) {
            logger.lifecycle("Wrote ${display(target)}")
        }
    }

    /**
     * Writes the options of the JVM, with a cache that makes it start faster. The cache only fits the JVM and the SDK that
     * it was made with, so it's always made again.
     */
    private fun writeOptions(dir: File) {
        val options = dir.resolve("options")
        val cache = dir.resolve("sdk.aot")
        // before the cache is deleted, which these don't need
        options.writeText(JVM_OPTIONS.joinToString("") { "$it\n" })
        try {
            Files.deleteIfExists(cache.toPath())
        } catch (e: FileSystemException) {
            throw GradleException("Couldn't replace $cache. If a scenario is running, wait for its end and try again.", e)
        }
        val java = findJava()
        val problem = if (java == null) "it isn't there" else createCache(java)
        if (cache.isFile) {
            options.appendText(CACHE_OPTIONS.joinToString("") { "$it\n" })
        } else {
            logger.warn("The scenarios can't run yet, they need `java` 25 or higher in PATH: $problem")
        }
    }

    /**
     * The one that the AI tool will run. Only its name isn't enough: Windows would take the one that runs Gradle first.
     */
    private fun findJava(): File? = System.getenv("PATH").orEmpty().split(File.pathSeparatorChar)
        .flatMap { dir -> listOf("java.exe", "java").map { File(dir.trim('"'), it) } }
        .firstOrNull { it.isFile }

    /**
     * @return the first line that it has printed, which tells what is wrong if there is no cache
     */
    private fun createCache(java: File): String? {
        val output = ByteArrayOutputStream()
        return try {
            execOperations.exec {
                workingDir = projectDir.get().asFile
                commandLine(
                    java.path, "-XX:VMOptionsFile=$SDK_PATH/options", "-XX:AOTCacheOutput=$SDK_PATH/sdk.aot",
                    // it must not play in the games that may be running
                    "-Dscenario.server=none", "-Dscenario.clients=none", "-jar", "$SDK_PATH/sdk.jar", "-"
                )
                standardInput = CACHED_SCENARIO.byteInputStream()
                standardOutput = output
                errorOutput = output
                isIgnoreExitValue = true
            }
            output.toString().lines().firstOrNull { it.isNotBlank() && !it.startsWith("Picked up ") }
        } catch (e: GradleException) {
            e.message
        }
    }

    /**
     * The skill in the SDK, with what only the project knows.
     */
    private fun createSkill(sdk: File): String {
        val template = ZipFile(sdk).use { zip ->
            zip.getInputStream(zip.getEntry("io/typst/scenario/SKILL.md")).use { it.readBytes() }.decodeToString()
        }
        val folder = if (isSubproject()) "the folder `${projectPath()}` of the project" else "the top folder of the project"
        val gradlew = gradlew()
        val values = mapOf(
            "name" to skillName.get(),
            "folder" to folder,
            "command" to "java -XX:VMOptionsFile=$SDK_PATH/options -jar $SDK_PATH/sdk.jar",
            // of the example
            "player" to "alice",
            "log" to ".gradle/spigradle-debug/paper/logs/latest.log",
            "games" to """
                - `$gradlew ${debugTaskName.get()}` builds the plugin and starts the server.
                - `$gradlew ${ClientTask.RUN_TASK_NAME} --hidden` runs until the client is closed, so run it in the background. It joins the server by itself. Leave out `--hidden` only if the user wants to see the window.
                - If the client doesn't start, it may be waiting for the user to sign in: give them the URL in its output.
            """.trimIndent(),
        )
        return PLACEHOLDER.replace(template) { match ->
            values[match.groupValues[1]] ?: throw IllegalStateException("Unknown placeholder in the skill: ${match.value}")
        }
    }

    private fun isSubproject(): Boolean = projectDir.get().asFile != rootDir.get().asFile

    private fun projectPath(): String = projectDir.get().asFile.relativeTo(rootDir.get().asFile).invariantSeparatorsPath

    /**
     * Gradle, seen from the project, whose tasks it runs then.
     */
    private fun gradlew(): String {
        val root = rootDir.get().asFile.relativeTo(projectDir.get().asFile).invariantSeparatorsPath
        return "${root.ifEmpty { "." }}/gradlew"
    }

    private fun display(file: File): String {
        val root = rootDir.get().asFile
        return if (file.startsWith(root)) file.relativeTo(root).path else file.path
    }

    companion object {
        const val TASK_NAME: String = "setupScenario"

        // the skill has it too
        private const val SDK_PATH = ".gradle/scenario"
        private val PLACEHOLDER = Regex("<<([a-z-]+)>>")
        private val JVM_OPTIONS = listOf("-XX:TieredStopAtLevel=1", "-XX:+UseSerialGC")
        private val CACHE_OPTIONS = listOf(
            "-XX:AOTCache=$SDK_PATH/sdk.aot",
            // a damaged cache is ignored instead of crashing
            "-XX:+VerifySharedSpaces",
            // and nothing is printed about it
            "-Xlog:disable",
        )

        /**
         * It ends at its first line, since there is no game. The cache is about compiling it.
         */
        private val CACHED_SCENARIO = """
            var player = client("Player");
            player.chat("/shop");
            eventually(() -> player.messages().contains("Shop"), true);
            check(server().java("return 1;"), 1);
        """.trimIndent()

        /**
         * `scenario` for the root project, and `scenario-<path>` for the others. Only the characters that every AI tool
         * allows are left.
         */
        internal fun createSkillName(projectPath: String): String {
            if (projectPath == ":") return "scenario"
            val name = projectPath.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
                .ifEmpty { Integer.toHexString(projectPath.hashCode()) }
            return "scenario-$name".take(64).trimEnd('-')
        }

        /**
         * @param debugCtx the context which the debug tasks are registered with
         */
        internal fun register(project: Project, debugCtx: DebugRegistrationContext) {
            val runDebugTaskName = debugCtx.getRunDebugTaskName(project)
            val setupScenario = project.tasks.register(TASK_NAME, ScenarioSetupTask::class.java) {
                group = debugCtx.taskGroupName

                rootDir.set(project.rootDir)
                projectDir.set(project.projectDir)
                homeDir.fileProvider(project.providers.systemProperty("user.home").map { File(it) })
                sdkDir.set(project.layout.projectDirectory.dir(SDK_PATH))
                pluginFile.set(debugCtx.getDebugArtifactDir(project).resolve("scenario-paper.jar"))
                skillName.set(createSkillName(project.path))
                debugTaskName.set(runDebugTaskName)
            }
            // the debug tasks don't need it, but the server has to start with the plugin if both are requested
            val debugTaskNames = setOf(runDebugTaskName, "copyArtifactJar", "preparePluginDependencies")
            project.tasks.matching { it.name in debugTaskNames }.configureEach {
                mustRunAfter(setupScenario)
            }
        }
    }
}
