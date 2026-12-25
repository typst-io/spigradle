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

import io.typst.spigradle.debug.DebugExtension
import io.typst.spigradle.debug.DebugRegistrationContext
import org.gradle.api.Project
import org.gradle.api.file.Directory
import org.gradle.api.plugins.ExtensionAware
import org.gradle.api.tasks.Delete
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaToolchainService
import java.io.File
import java.util.Properties

internal object ClientTask {
    const val RUN_TASK_NAME: String = "runClient"
    const val DOWNLOAD_TASK_NAME: String = "downloadClient"

    // of all the supported versions of Minecraft
    private const val MINIMUM_JAVA_VERSION = 25

    /**
     * Adds the `client` block to the [debug] extension.
     */
    fun createExtension(project: Project, debug: DebugExtension): ClientExtension =
        (debug as ExtensionAware).extensions.create("client", ClientExtension::class.java).apply {
            version.convention(debug.version)
            javaHome.convention(debug.javaVersion.flatMap { javaVersion ->
                if (javaVersion.asInt() >= MINIMUM_JAVA_VERSION || hasSupportedJavaHome(debug)) debug.javaHome else {
                    project.extensions.getByType(JavaToolchainService::class.java).launcherFor {
                        languageVersion.set(JavaLanguageVersion.of(MINIMUM_JAVA_VERSION))
                    }.map { it.metadata.installationPath }
                }
            })
        }

    /**
     * Whether the client can run with `debugSpigot.javaHome`, which the user may have set without `javaVersion`.
     */
    private fun hasSupportedJavaHome(debug: DebugExtension): Boolean {
        val javaHome = try {
            debug.javaHome.orNull?.asFile
        } catch (_: Exception) {
            null // no toolchain of javaVersion, which the client doesn't need
        }
        val version = javaHome?.let { findJavaVersion(it) }
        return version != null && version >= MINIMUM_JAVA_VERSION
    }

    /**
     * The major version of the Java installation at [javaHome] by its `release` file, or null if it's unknown.
     */
    internal fun findJavaVersion(javaHome: File): Int? {
        val file = javaHome.resolve("release")
        if (!file.isFile) return null
        val version = Properties().apply { file.reader().use { load(it) } }.getProperty("JAVA_VERSION") ?: return null
        // 1.8.0_402, 17.0.9, 25
        return version.trim('"').removePrefix("1.").takeWhile { it.isDigit() }.toIntOrNull()
    }

    /**
     * The directory that the client runs in.
     */
    internal fun getGameDir(project: Project): Directory =
        project.layout.projectDirectory.dir(".gradle/spigradle-debug/client")

    /**
     * Registers the tasks to run a client.
     *
     * ## Tasks Created
     *
     * - **`runClient`** - [ClientRunTask]
     *   - Runs only the client, not the debug server
     *   - **Dependencies:** `downloadClient`
     * - **`downloadClient`** - [ClientDownloadTask]
     *   - Downloads the client and the mods it needs into the global cache
     * - **`cleanCacheClient`** - [Delete]
     *   - Cleans the global cache of the clients
     *
     * @param debugCtx the context which the debug tasks are registered with
     */
    fun register(project: Project, debugCtx: DebugRegistrationContext, extension: ClientExtension) {
        val cacheDir = project.gradle.gradleUserHomeDir.resolve("spigradle-debug-jars/client")
        val downloadClient = project.tasks.register(DOWNLOAD_TASK_NAME, ClientDownloadTask::class.java) {
            group = debugCtx.taskGroupName

            version.set(extension.version)
            fabricLoaderVersion.set(extension.fabricLoaderVersion)
            this.cacheDir.set(cacheDir)
            launchFile.set(project.layout.file(project.provider {
                val name = "launch-${extension.fabricLoaderVersion.get()}.json"
                cacheDir.resolve("versions/${extension.version.get()}/$name")
            }))
            offline.set(project.gradle.startParameter.isOffline)
        }
        project.tasks.register("cleanCacheClient", Delete::class.java) {
            group = debugCtx.taskGroupName
            description = "Clean the global cache of the clients: \$GRADLE_USER_HOME/spigradle-debug-jars/client"

            delete(cacheDir)
        }
        project.tasks.register(RUN_TASK_NAME, ClientRunTask::class.java) {
            group = debugCtx.taskGroupName

            launchFile.set(downloadClient.flatMap { it.launchFile })
            javaPath.set(extension.javaHome.map { it.file("bin/java").asFile.absolutePath })
            version.set(extension.version)
            jvmArgs.set(extension.jvmArgs)
            hidden.set(extension.hidden)
            gameDir.set(getGameDir(project))
            mcpDir.set(debugCtx.getMcpDir(project))
            serverDir.set(debugCtx.getPlatformDebugDir(project))
            serverProgramArgs.set(debugCtx.programArgs)
        }
    }
}
