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

import io.typst.spigradle.GradleInstallLog
import io.typst.spigradle.core.client.ClientInstaller
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault

/**
 * Downloads the Minecraft client, Fabric Loader and the mods from others that [ClientRunTask] needs.
 *
 * - The client, its libraries and its assets come from Mojang, about 500 MB for the first version.
 * - Fabric Loader comes from the Maven repository of Fabric.
 * - The mods are Fabric API from Modrinth, and [DevAuth](https://github.com/DJtheRedstoner/DevAuth), which signs in
 *   to a Microsoft account.
 *
 * All of them are kept in the global cache, `$GRADLE_USER_HOME/spigradle-debug-jars/client`, and shared by projects.
 * Nothing is downloaded or queried once [launchFile] is written, so the task also works offline from then on.
 *
 * @see ClientRunTask
 */
@DisableCachingByDefault(because = "It keeps the files in its own global cache")
abstract class ClientDownloadTask : DefaultTask() {
    init {
        description = "Download the Minecraft client and the mods it needs"
        offline.convention(false)
        // the files of the launch file can be deleted, the task checks them by itself
        outputs.upToDateWhen { false }
    }

    /**
     * The Minecraft version of the client, 26.1 or higher.
     */
    @get:Input
    abstract val version: Property<String>

    @get:Input
    abstract val fabricLoaderVersion: Property<String>

    /**
     * The global cache directory to download the files into.
     */
    @get:Internal
    abstract val cacheDir: DirectoryProperty

    /**
     * The file describing how to launch the client, written after everything is downloaded.
     */
    @get:OutputFile
    abstract val launchFile: RegularFileProperty

    /**
     * Whether Gradle runs with `--offline`.
     */
    @get:Internal
    abstract val offline: Property<Boolean>

    @TaskAction
    fun download() {
        val mcVersion = version.get()
        if (!ClientInstaller.isSupported(mcVersion)) {
            throw GradleException(
                "The client needs Minecraft ${ClientInstaller.MINIMUM_VERSION} or higher, but its version is $mcVersion. " +
                        "Set another version with 'debugSpigot.client.version', which is 'debugSpigot.version' " +
                        "by default."
            )
        }
        val launchPath = launchFile.get().asFile.toPath()
        val installer = ClientInstaller(
            mcVersion, fabricLoaderVersion.get(), cacheDir.get().asFile.toPath(), GradleInstallLog(logger)
        )
        if (installer.isInstalled(launchPath)) {
            didWork = false
            return
        }
        if (offline.get()) {
            throw GradleException("The Minecraft $mcVersion client isn't downloaded yet, run without --offline")
        }
        installer.install(launchPath)
    }
}
