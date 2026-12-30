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

package io.typst.spigradle.intellij.preview

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.JavaSdkType
import com.intellij.openapi.roots.LibraryOrderEntry
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.OrderEnumerator
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.psi.PsiElement
import io.typst.spigradle.intellij.SpigradleBundle.message
import io.typst.spigradle.intellij.preview.render.MinecraftAssetService
import io.typst.spigradle.intellij.preview.render.MinecraftAssets
import io.typst.spigradle.intellij.versions.MavenCoordinate
import io.typst.spigradle.intellij.versions.SpigradleVersionService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.uast.UMethod
import org.jetbrains.uast.getUParentForIdentifier
import org.jetbrains.uast.toUElementOfType
import java.io.BufferedWriter
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/** Builds, runs and talks to the preview runner of the selected view function. */
@Service(Service.Level.PROJECT)
class ViewPreviewService(private val project: Project, private val scope: CoroutineScope) : Disposable {
    enum class Phase { IDLE, BUILDING, STARTING, RUNNING, FAILED, STOPPED }

    data class LogLine(val kind: Kind, val text: String) {
        enum class Kind { CHAT, NOTE, OUTPUT, ERROR }
    }

    data class State(
        val phase: Phase = Phase.IDLE,
        val target: ViewPreviewTarget? = null,
        val view: RenderedView? = null,
        val busy: Boolean = false,
        val error: String? = null,
        val errorDetails: String? = null,
        val minecraftVersion: String? = null,
        val assets: MinecraftAssets? = null,
        val assetStatus: String? = null,
        val log: List<LogLine> = emptyList(),
        /** Values made up for the function's parameters and its class. */
        val arguments: List<PreviewArgument> = emptyList(),
    )

    private val stateFlow = MutableStateFlow(State())
    val state: StateFlow<State> = stateFlow

    private var job: Job? = null
    private var assetJob: Job? = null

    @Volatile
    private var runner: Runner? = null

    /** One command after the other, in the order of the clicks. */
    private val commands = Dispatchers.IO.limitedParallelism(1)

    private class Runner(val process: Process, private val stdin: BufferedWriter) {
        /** Writes [command] as one line, whoever else is sending one. */
        @Synchronized
        fun send(command: String) {
            stdin.write(command + "\n")
            stdin.flush()
        }
    }

    /** Gutter entry point: resolves the function under [element] and previews it. */
    fun previewAt(element: PsiElement) {
        scope.launch {
            val result = readAction {
                val method = getUParentForIdentifier(element) as? UMethod
                    ?: element.toUElementOfType<UMethod>()
                    ?: return@readAction ViewPreviewTarget.Result.Failure("no function here")
                ViewPreviewTarget.create(method)
            }
            when (result) {
                is ViewPreviewTarget.Result.Success -> preview(result.target)
                is ViewPreviewTarget.Result.Failure -> notify(message("preview.error.target", result.reason))
            }
        }
    }

    fun preview(target: ViewPreviewTarget) {
        job?.cancel()
        stopRunner()
        stateFlow.value = State(phase = Phase.BUILDING, target = target, assets = stateFlow.value.assets)
        showToolWindow()
        job = scope.launch {
            try {
                run(target)
            } catch (e: CancellationException) {
                throw e
            } catch (e: PreviewException) {
                fail(e.message ?: "", e.details)
            } catch (e: Exception) {
                LOG.warn("Preview failed", e)
                fail(e.message ?: e.javaClass.simpleName, e.stackTraceToString())
            }
        }
    }

    fun rerun() {
        val target = stateFlow.value.target ?: return
        scope.launch {
            // The PSI may have moved since the last run; resolve the function again.
            val refreshed = readAction {
                val element = target.pointer.element ?: return@readAction null
                val method = element.toUElementOfType<UMethod>() ?: getUParentForIdentifier(element) as? UMethod
                method?.let { (ViewPreviewTarget.create(it) as? ViewPreviewTarget.Result.Success)?.target }
            }
            preview(refreshed ?: target)
        }
    }

    fun click(slot: Int, click: String) = send("click $slot $click")

    fun closeView() = send("close")

    fun reopen() = send("reopen")

    /** Replaces a made-up value and opens the view again; the edit is kept for later previews of the function. */
    fun setArgument(path: String, token: String) =
        editArguments("set ${RunnerProtocol.encode(path)} ${RunnerProtocol.encode(token)}") { it + (path to token) }

    /** Drops the edit of one value, or of all when [path] is null. */
    fun resetArgument(path: String?) =
        editArguments(if (path == null) "reset" else "reset ${RunnerProtocol.encode(path)}") { if (path == null) emptyMap() else it - path }

    /** A running preview answers with the edits it accepted, see [handle]; a new one reads the stored edits when it starts. */
    private fun editArguments(command: String, edit: (Map<String, String>) -> Map<String, String>) {
        if (runner != null) return send(command)
        val target = stateFlow.value.target ?: return
        val arguments = ViewPreviewArguments.getInstance(project)
        arguments.set(target.key, edit(arguments.get(target.key)))
        rerun()
    }

    fun stop() {
        job?.cancel()
        stopRunner()
        stateFlow.update { if (it.phase == Phase.IDLE) it else it.copy(phase = Phase.STOPPED, busy = false) }
    }

    private suspend fun run(target: ViewPreviewTarget) {
        withContext(Dispatchers.EDT) { FileDocumentManager.getInstance().saveAllDocuments() }
        val api = readAction { detectApi(target.module) }
        stateFlow.update { it.copy(minecraftVersion = api.minecraftVersion) }
        loadAssets(api.minecraftVersion)

        val settings = ViewPreviewSettings.getInstance().state
        val mockBukkit = settings.mockBukkitOverride?.takeIf { it.isNotBlank() }?.let(MavenCoordinate::parse)
            ?: if (api.hasMockBukkit) null
            else api.minecraftVersion?.let { SpigradleVersionService.getInstance().mockBukkit(it) }
        if (mockBukkit != null) log(LogLine.Kind.NOTE, message("preview.log.mockbukkit", mockBukkit.notation))

        val classpath = GradlePreviewBuild.resolveClasspath(project, target, mockBukkit)
        classpath.notes.forEach { log(LogLine.Kind.NOTE, it) }
        stateFlow.update { it.copy(phase = Phase.STARTING) }

        val java = classpath.java?.takeIf { Files.isRegularFile(java.nio.file.Path.of(it)) }
            ?: readAction { sdkJava(target.module) }
            ?: throw PreviewException(message("preview.error.no.java"))
        start(target, java, classpath)
    }

    private suspend fun start(target: ViewPreviewTarget, java: String, classpath: RunnerProtocol.ClasspathResult) {
        val classpathFile = Files.createTempFile(PreviewFiles.workDir(), "runtime", ".classpath")
        Files.write(classpathFile, classpath.classpath, StandardCharsets.UTF_8)
        val argumentsFile = Files.createTempFile(PreviewFiles.workDir(), "runtime", ".arguments")
        val edits = ViewPreviewArguments.getInstance(project).get(target.key)
        Files.write(argumentsFile, RunnerProtocol.argumentLines(target.parameters, edits), StandardCharsets.UTF_8)
        val runnerJar = PreviewFiles.runnerJar()
        val workDir = PreviewFiles.workDir().resolve("server").also { Files.createDirectories(it) }
        val command = GeneralCommandLine(buildList {
            add(java)
            // An agent on the boot class path turns class data sharing off, with a warning unless it is off already.
            classpath.agent?.let { addAll(listOf("-javaagent:$it", "-Xshare:off")) }
            // Keeps Byte Buddy, which Mockito uses, from calling sun.misc.Unsafe; newer Java versions warn about that.
            add("-Dnet.bytebuddy.safe=true")
            addAll(listOf("-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8"))
            addAll(listOf("-cp", runnerJar.toString(), PreviewFiles.RUNNER_MAIN))
            addAll(listOf("--classpath-file", classpathFile.toString()))
            addAll(listOf("--arguments-file", argumentsFile.toString()))
            addAll(listOf("--class", target.className, "--method", target.methodName))
            target.descriptor?.let { addAll(listOf("--descriptor", it)) }
        }).withWorkingDirectory(workDir).withCharset(StandardCharsets.UTF_8)

        val process = withContext(Dispatchers.IO) { command.createProcess() }
        val stdin = process.outputStream.bufferedWriter(StandardCharsets.UTF_8)
        runner = Runner(process, stdin)
        val firstEvent = MutableStateFlow(false)

        scope.launch(Dispatchers.IO) {
            process.errorStream.bufferedReader(StandardCharsets.UTF_8).useLines { lines ->
                lines.forEach { line -> if (line.isNotBlank()) log(LogLine.Kind.OUTPUT, line) }
            }
        }
        val reader = scope.launch(Dispatchers.IO) {
            process.inputStream.bufferedReader(StandardCharsets.UTF_8).useLines { lines ->
                for (line in lines) {
                    // A runner that was replaced or stopped may still print while it exits.
                    if (runner?.process !== process) continue
                    val event = try {
                        RunnerProtocol.parse(line)
                    } catch (e: Exception) {
                        LOG.warn("Malformed preview event: $line", e)
                        null
                    }
                    if (event == null) {
                        if (line.isNotBlank()) log(LogLine.Kind.OUTPUT, line)
                        continue
                    }
                    firstEvent.value = true
                    handle(event)
                }
            }
            val exit = process.waitFor()
            Files.deleteIfExists(classpathFile)
            Files.deleteIfExists(argumentsFile)
            if (runner?.process === process) {
                runner = null
                log(LogLine.Kind.NOTE, message("preview.log.exited", exit))
                stateFlow.update { if (it.phase == Phase.FAILED) it else it.copy(phase = Phase.STOPPED, busy = false) }
            }
        }

        val started = withTimeoutOrNull(TimeUnit.MINUTES.toMillis(2)) {
            while (!firstEvent.value && reader.isActive) kotlinx.coroutines.delay(50)
            true
        }
        if (started == null) {
            stopRunner()
            throw PreviewException(message("preview.error.timeout"))
        }
        if (!firstEvent.value) throw PreviewException(message("preview.error.exited"))
    }

    private fun handle(event: RunnerEvent) {
        val target = stateFlow.value.target
        event.edits?.let { edits -> if (target != null) ViewPreviewArguments.getInstance(project).set(target.key, edits) }
        when (event) {
            is RunnerEvent.Render -> {
                event.view.messages.forEach { log(LogLine.Kind.CHAT, it) }
                event.view.notes.forEach { log(LogLine.Kind.NOTE, it) }
                stateFlow.update {
                    it.copy(
                        phase = Phase.RUNNING, view = event.view, busy = false, error = null, errorDetails = null,
                        arguments = event.arguments,
                    )
                }
            }

            is RunnerEvent.Error -> {
                event.notes.forEach { log(LogLine.Kind.NOTE, it) }
                log(LogLine.Kind.ERROR, event.message)
                stateFlow.update {
                    val arguments = event.arguments.ifEmpty { it.arguments }
                    if (event.open) {
                        it.copy(busy = false, error = event.message, errorDetails = event.trace, arguments = arguments)
                    } else {
                        it.copy(
                            phase = Phase.FAILED, view = null, busy = false, error = event.message, errorDetails = event.trace,
                            arguments = arguments,
                        )
                    }
                }
            }
        }
    }

    private fun send(command: String) {
        val current = runner ?: return
        stateFlow.update { it.copy(busy = true) }
        scope.launch(commands) {
            try {
                current.send(command)
            } catch (e: java.io.IOException) {
                stateFlow.update { it.copy(busy = false) }
                log(LogLine.Kind.ERROR, message("preview.error.send", e.message ?: ""))
            }
        }
    }

    private fun loadAssets(minecraftVersion: String?) {
        if (!ViewPreviewSettings.getInstance().state.downloadTextures) {
            stateFlow.update { it.copy(assets = null, assetStatus = message("preview.assets.disabled")) }
            return
        }
        val wanted = ViewPreviewSettings.getInstance().state.textureVersion?.takeIf { it.isNotBlank() } ?: minecraftVersion
        val current = stateFlow.value.assets
        if (current != null && (wanted == null || current.requestedVersion == wanted)) return
        assetJob?.cancel()
        assetJob = scope.launch {
            stateFlow.update { it.copy(assetStatus = message("preview.assets.loading")) }
            val assets = MinecraftAssetService.getInstance().assets(project, wanted)
            stateFlow.update {
                it.copy(
                    assets = assets ?: it.assets,
                    assetStatus = if (assets == null) message("preview.assets.failed") else null,
                )
            }
        }
    }

    private fun fail(error: String, details: String?) {
        stopRunner()
        log(LogLine.Kind.ERROR, error)
        stateFlow.update { it.copy(phase = Phase.FAILED, busy = false, error = error, errorDetails = details) }
    }

    private fun log(kind: LogLine.Kind, text: String) {
        stateFlow.update { it.copy(log = (it.log + LogLine(kind, text)).takeLast(MAX_LOG)) }
    }

    private fun stopRunner() {
        val current = runner ?: return
        runner = null
        try {
            current.send("exit")
        } catch (_: java.io.IOException) {
            // Already gone.
        }
        val process = current.process
        scope.launch(Dispatchers.IO) {
            if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly()
        }
    }

    private fun showToolWindow() {
        scope.launch(Dispatchers.EDT) {
            val toolWindow = ToolWindowManager.getInstance(project).getToolWindow(ViewPreviewToolWindowFactory.ID) ?: return@launch
            toolWindow.isAvailable = true
            toolWindow.show()
        }
    }

    private fun notify(text: String) {
        NotificationGroupManager.getInstance().getNotificationGroup("Spigradle")
            .createNotification(text, NotificationType.WARNING)
            .notify(project)
    }

    override fun dispose() {
        job?.cancel()
        runner?.process?.destroyForcibly()
        runner = null
    }

    /** What the module compiles against, read from the imported Gradle libraries. */
    data class ApiInfo(val minecraftVersion: String?, val hasPaperApi: Boolean, val hasMockBukkit: Boolean)

    private fun detectApi(module: Module): ApiInfo {
        var minecraftVersion: String? = null
        var paper = false
        var mockBukkit = false
        OrderEnumerator.orderEntries(module).recursively().forEach { entry ->
            val name = (entry as? LibraryOrderEntry)?.libraryName ?: return@forEach true
            val coordinate = LIBRARY_NAME.find(name)?.let { MavenCoordinate(it.groupValues[1], it.groupValues[2], it.groupValues[3]) }
                ?: return@forEach true
            when {
                coordinate.artifact in API_ARTIFACTS -> {
                    if (coordinate.artifact == "paper-api") paper = true
                    if (minecraftVersion == null) minecraftVersion = minecraftVersionOf(coordinate.version)
                }

                coordinate.artifact.startsWith("mockbukkit-v", ignoreCase = true) -> mockBukkit = true
            }
            true
        }
        return ApiInfo(minecraftVersion, paper, mockBukkit)
    }

    private fun sdkJava(module: Module): String? {
        val sdk = ModuleRootManager.getInstance(module).sdk ?: ProjectRootManager.getInstance(project).projectSdk ?: return null
        return (sdk.sdkType as? JavaSdkType)?.getVMExecutablePath(sdk)
    }

    companion object {
        private val LOG = logger<ViewPreviewService>()
        private const val MAX_LOG = 400
        private val LIBRARY_NAME = Regex("^Gradle: ([^:\\s]+):([^:\\s]+):([^:@\\s]+)")
        private val API_ARTIFACTS = setOf("paper-api", "spigot-api", "bukkit", "purpur-api", "folia-api")

        /** `26.4.1.build.74-alpha` -> `26.4.1`, `1.21.11-R0.1-SNAPSHOT` -> `1.21.11`. */
        fun minecraftVersionOf(apiVersion: String): String =
            apiVersion.substringBefore(".build.").removeSuffix("-SNAPSHOT").removeSuffix("-R0.1").substringBefore("-R0.")

        fun getInstance(project: Project): ViewPreviewService = project.service()
    }
}
