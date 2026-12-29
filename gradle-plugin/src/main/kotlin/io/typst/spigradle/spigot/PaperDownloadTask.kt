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

package io.typst.spigradle.spigot

import io.typst.spigradle.GradleInstallLog
import io.typst.spigradle.core.server.PaperInstaller
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault
import java.nio.file.Files

/**
 * Downloads a Paper (or Spigot) server JAR from PaperMC's download API.
 *
 * This task automates the process of downloading a specific version of the Paper server
 * for local development and debugging. It performs the following steps:
 *
 * 1. Queries the PaperMC API at `https://fill.papermc.io/v3/projects/paper/versions/{version}/builds`
 *    to get the list of available builds for the specified version
 * 2. Selects the latest build from the response, regardless of its channel (ALPHA, BETA, STABLE)
 * 3. Skips the download if the cached JAR already matches the checksum of that build
 * 4. Otherwise downloads the JAR file and writes it to the configured output location
 *
 * The task always runs, because a newer build can be published while the version stays the same.
 * When offline, or when the API can't be reached, an already cached JAR is used as is.
 *
 * The downloaded JAR is cached in the global Spigradle cache directory
 * (`$GRADLE_USER_HOME/spigradle-debug-jars/`) and used by the debug system to run
 * a local server for plugin testing.
 *
 * @throws IllegalStateException if the API response doesn't match the expected schema
 * @see io.typst.spigradle.debug.DebugTask
 */
@DisableCachingByDefault(because = "A newer build can be published while the version stays the same")
abstract class PaperDownloadTask : DefaultTask() {
    init {
        group = "spigradle debug"
        description = "Download the latest paper jar"
        offline.convention(false)
        outputs.upToDateWhen { false }
    }

    /**
     * The Minecraft version to download (e.g., "1.21.4", "1.20.6").
     *
     * This version string is used to query the PaperMC API for available builds.
     */
    @get:Input
    abstract val version: Property<String>

    /**
     * The output file location where the downloaded Paper JAR will be saved.
     *
     * Typically points to the global Spigradle cache directory at
     * `$GRADLE_USER_HOME/spigradle-debug-jars/`.
     */
    @get:OutputFile
    abstract val outputFile: RegularFileProperty

    /**
     * Whether Gradle runs with `--offline`; if so, the cached JAR is used without querying the API.
     */
    @get:Internal
    abstract val offline: Property<Boolean>

    @TaskAction
    fun download() {
        val version = version.get()
        val target = outputFile.get().asFile.toPath()
        if (offline.get()) {
            if (!Files.isRegularFile(target)) {
                throw GradleException("Paper $version isn't downloaded yet, run without --offline")
            }
            didWork = false
            return
        }
        didWork = PaperInstaller(version, GradleInstallLog(logger)).install(target)
    }
}
