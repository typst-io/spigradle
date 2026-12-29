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

import io.typst.spigradle.replaceFileIfChanged
import org.gradle.api.GradleException
import java.io.File
import java.nio.file.FileSystemException

/**
 * The jars of the project scenario that Spigradle contains to play in the games, see its `scenario-bridge/README.md`.
 */
internal enum class ScenarioJar(private val resource: String, private val user: String) {
    SDK("scenario-core.jar", "a scenario"),
    PLUGIN("scenario-paper.jar", "the debug server"),
    MOD("scenario-fabric.jar", "the client");

    /**
     * Whether this build of Spigradle contains the jar.
     */
    val isBundled: Boolean
        get() = ScenarioJar::class.java.getResource("/scenario/$resource") != null

    /**
     * Writes the jar to [target] if its content differs.
     *
     * @return whether it's written
     */
    fun writeTo(target: File): Boolean {
        val jar = ScenarioJar::class.java.getResourceAsStream("/scenario/$resource")
            ?: throw IllegalStateException("This build of Spigradle doesn't contain $resource")
        return writeTo(target, jar.use { it.readBytes() })
    }

    internal fun writeTo(target: File, bytes: ByteArray): Boolean = try {
        // never write into the file itself, a running program would read a broken jar
        replaceFileIfChanged(target.toPath(), bytes)
    } catch (e: FileSystemException) {
        throw GradleException("Couldn't replace $target. If $user is running, stop it first and try again.", e)
    }
}
