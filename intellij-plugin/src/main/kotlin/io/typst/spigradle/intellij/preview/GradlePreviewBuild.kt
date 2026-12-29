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

import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.externalSystem.model.execution.ExternalSystemTaskExecutionSettings
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskId
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskNotificationListener
import com.intellij.openapi.externalSystem.service.execution.ProgressExecutionMode
import com.intellij.openapi.externalSystem.service.internal.ExternalSystemProcessingManager
import com.intellij.openapi.externalSystem.task.TaskCallback
import com.intellij.openapi.externalSystem.util.ExternalSystemUtil
import com.intellij.openapi.externalSystem.util.task.TaskExecutionSpec
import com.intellij.openapi.project.Project
import com.intellij.util.execution.ParametersListUtil
import io.typst.spigradle.intellij.SpigradleBundle
import io.typst.spigradle.intellij.versions.MavenCoordinate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.jetbrains.plugins.gradle.util.GradleConstants
import java.nio.file.Files
import java.nio.file.Path
import kotlin.coroutines.resume
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.readText

class PreviewException(message: String, val details: String? = null) : Exception(message)

/** Runs `spigradleViewPreview` through the IDE's Gradle integration, so the build output shows in the Run window. */
object GradlePreviewBuild {
    const val TASK_NAME = "spigradleViewPreview"

    /** Creates stand-ins for the classes a view function needs. It must support the Java versions projects run on. */
    private const val MOCKITO = "org.mockito:mockito-core:5.25.0"

    suspend fun resolveClasspath(
        project: Project,
        target: ViewPreviewTarget,
        mockBukkit: MavenCoordinate?,
    ): RunnerProtocol.ClasspathResult {
        val out = Files.createTempFile(PreviewFiles.workDir(), "classpath", ".json")
        out.deleteIfExists()
        val parameters = buildList {
            add("--init-script")
            add(PreviewFiles.initScript().toString())
            add("--no-configuration-cache")
            add("-Pspigradle.preview.out=$out")
            add("-Pspigradle.preview.project=${target.gradleProjectPath}")
            add("-Pspigradle.preview.sourceSet=${target.sourceSetName}")
            add("-Pspigradle.preview.mockito=$MOCKITO")
            if (mockBukkit != null) add("-Pspigradle.preview.mockbukkit=${mockBukkit.notation}")
        }
        val settings = ExternalSystemTaskExecutionSettings().apply {
            externalProjectPath = target.rootProjectPath
            taskNames = listOf(taskPath(target.gradleProjectPath))
            scriptParameters = ParametersListUtil.join(parameters)
            externalSystemIdString = GradleConstants.SYSTEM_ID.id
        }
        val succeeded = withContext(Dispatchers.EDT) {
            suspendCancellableCoroutine { continuation ->
                val stopper = BuildStopper()
                continuation.invokeOnCancellation { stopper.stop() }
                val callback = object : TaskCallback {
                    override fun onSuccess() {
                        if (continuation.isActive) continuation.resume(true)
                    }

                    override fun onFailure() {
                        if (continuation.isActive) continuation.resume(false)
                    }
                }
                ExternalSystemUtil.runTask(
                    TaskExecutionSpec.create()
                        .withProject(project)
                        .withSystemId(GradleConstants.SYSTEM_ID)
                        .withExecutorId(DefaultRunExecutor.EXECUTOR_ID)
                        .withSettings(settings)
                        .withProgressExecutionMode(ProgressExecutionMode.IN_BACKGROUND_ASYNC)
                        .withActivateToolWindowBeforeRun(false)
                        .withListener(stopper)
                        .withCallback(callback)
                        .build()
                )
            }
        }
        if (!succeeded || !out.exists()) {
            throw PreviewException(SpigradleBundle.message("preview.error.gradle"))
        }
        return try {
            RunnerProtocol.parseClasspath(out.readText())
        } finally {
            out.deleteIfExists()
        }
    }

    /** Stops the build of a preview that nobody waits for anymore, also if it starts only after that. */
    private class BuildStopper : ExternalSystemTaskNotificationListener {
        private var id: ExternalSystemTaskId? = null
        private var isStopped = false

        override fun onStart(projectPath: String, id: ExternalSystemTaskId) {
            val isLate = synchronized(this) {
                this.id = id
                isStopped
            }
            if (isLate) stop(id)
        }

        fun stop() {
            val running = synchronized(this) {
                isStopped = true
                id
            }
            running?.let(::stop)
        }

        private fun stop(id: ExternalSystemTaskId) {
            // It talks to the Gradle daemon, which the UI must not wait for.
            ApplicationManager.getApplication().executeOnPooledThread {
                ExternalSystemProcessingManager.getInstance().findTask(id)?.cancel()
            }
        }
    }

    fun taskPath(gradleProjectPath: String): String =
        if (gradleProjectPath == ":" || gradleProjectPath.isEmpty()) ":$TASK_NAME" else "$gradleProjectPath:$TASK_NAME"
}

/** Files the preview keeps in the IDE system directory. */
object PreviewFiles {
    private const val RUNNER_RESOURCE = "/preview/spigradle-preview-runner.jar"
    private const val INIT_SCRIPT_RESOURCE = "/preview/spigradle-preview.init.gradle"
    const val RUNNER_MAIN = "io.typst.spigradle.preview.runner.PreviewMain"

    fun baseDir(): Path = PathManager.getSystemDir().resolve("spigradle").createDirectories()

    fun workDir(): Path = baseDir().resolve("preview").createDirectories()

    fun initScript(): Path = extract(INIT_SCRIPT_RESOURCE, "spigradle-preview.init.gradle")

    fun runnerJar(): Path = extract(RUNNER_RESOURCE, "spigradle-preview-runner.jar")

    /** Copies a bundled resource next to the work directory when it changed, e.g. after a plugin update. */
    @Synchronized
    private fun extract(resource: String, fileName: String): Path {
        val bytes = PreviewFiles::class.java.getResourceAsStream(resource)?.use { it.readBytes() }
            ?: throw PreviewException(SpigradleBundle.message("preview.error.missing.resource", resource))
        val target = workDir().resolve(fileName)
        if (target.exists() && Files.readAllBytes(target).contentEquals(bytes)) return target
        val temp = Files.createTempFile(workDir(), fileName, ".tmp")
        Files.write(temp, bytes)
        return try {
            Files.move(temp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            target
        } catch (e: java.io.IOException) {
            // A running preview still holds the old file open (Windows); use the fresh copy under its temporary name.
            temp
        }
    }
}
