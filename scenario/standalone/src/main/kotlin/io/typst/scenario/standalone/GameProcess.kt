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

package io.typst.scenario.standalone

import io.typst.spigradle.core.GameBridge
import java.io.File
import java.io.IOException
import java.time.Duration
import java.util.Properties
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * A game that goes on running after this program has ended, so the next scenario starts at once.
 *
 * @param name what the messages call it
 * @param dir the directory that it runs in
 */
internal class GameProcess(private val name: String, val dir: File) {
    /**
     * What the game prints. Its own log is in [dir], but it's written later, and not if the game can't start.
     */
    val output: File = dir.resolveSibling("${dir.name}.log")

    // which process it is, and what it was started with
    private val state: File = dir.resolveSibling("${dir.name}.process")

    /**
     * The process that was started last, or null if it has ended.
     */
    fun find(): ProcessHandle? {
        val properties = readState() ?: return null
        val pid = properties.getProperty("pid")?.toLongOrNull() ?: return null
        val startedAt = properties.getProperty("startedAt")?.toLongOrNull() ?: return null
        // the pid may belong to another program by now
        return ProcessHandle.of(pid).orElse(null)?.takeIf { it.isAlive && startOf(it) == startedAt }
    }

    /**
     * @return whether the running game was started with the same [setup]
     */
    fun isStartedWith(setup: String): Boolean = find() != null && readState()?.getProperty("setup") == setup

    /**
     * @param setup tells whether the game has to be restarted, see [isStartedWith]
     */
    fun start(command: List<String>, environment: Map<String, String>, setup: String): ProcessHandle {
        dir.mkdirs()
        val process = if (IS_WINDOWS) {
            ProcessBuilder(command)
                .redirectInput(File("NUL")).redirectErrorStream(true).redirectOutput(output)
        } else {
            // otherwise the game would end with the terminal, or with Ctrl+C in it
            ProcessBuilder(
                listOf("/bin/sh", "-c", "nohup \"$@\" > \"$0\" 2>&1 < /dev/null & echo $!", output.path) + command
            )
        }.directory(dir).apply { environment().putAll(environment) }.start()
        val handle = if (IS_WINDOWS) process.toHandle() else {
            val pid = process.inputStream.bufferedReader().readText().trim().toLong()
            ProcessHandle.of(pid).orElseThrow { startFailure("has stopped at once") }
        }
        val properties = Properties()
        properties["pid"] = handle.pid().toString()
        properties["startedAt"] = startOf(handle).toString()
        properties["setup"] = setup
        state.outputStream().use { properties.store(it, null) }
        return handle
    }

    /**
     * Waits until the game answers, and has finished starting.
     */
    fun awaitReady(process: ProcessHandle, timeout: Duration = Duration.ofMinutes(5)): GameBridge {
        val end = System.nanoTime() + timeout.toNanos()
        while (true) {
            val bridge = GameBridge.find(dir)?.takeIf { it.pid == process.pid() }
            try {
                if (bridge?.call("status")?.get("ready")?.value == true) return bridge
            } catch (_: IOException) {
                // it has just started, or it's stopping
            }
            if (!process.isAlive) throw startFailure("has stopped while it was starting")
            if (System.nanoTime() > end) throw startFailure("didn't start within ${timeout.toSeconds()} s")
            Thread.sleep(200)
        }
    }

    private fun startFailure(what: String): SetupException {
        val lines = if (output.isFile) output.readLines(Charsets.UTF_8).filter { it.isNotBlank() } else emptyList()
        return SetupException("The $name $what: see $output" + lines.takeLast(15).joinToString("") { "\n    $it" })
    }

    /**
     * Stops the game if it runs.
     *
     * @param askToStop tells it to stop by itself, which may take 30 s; it's killed at once if this is null
     * @return whether it has been running
     */
    fun stop(askToStop: ((GameBridge) -> Unit)? = null): Boolean {
        val process = find() ?: return false
        val bridge = GameBridge.find(dir)
        if (askToStop != null && bridge != null) {
            try {
                askToStop(bridge)
            } catch (_: IOException) {
                // it may stop before it answers
            }
            if (awaitExit(process, 30)) return true
        }
        process.destroyForcibly()
        if (!awaitExit(process, 10)) throw SetupException("The $name (pid ${process.pid()}) can't be stopped")
        return true
    }

    private fun awaitExit(process: ProcessHandle, seconds: Long): Boolean = try {
        process.onExit().get(seconds, TimeUnit.SECONDS)
        true
    } catch (_: TimeoutException) {
        false
    }

    private fun readState(): Properties? =
        if (!state.isFile) null else Properties().apply { state.inputStream().use { load(it) } }

    companion object {
        /**
         * Deletes [dir], which a game has used until now: Windows keeps the files of a process for a moment after its end.
         */
        fun deleteFolder(dir: File) {
            repeat(50) {
                if (dir.deleteRecursively()) return
                Thread.sleep(100)
            }
            throw SetupException("Couldn't delete $dir, since another program uses it")
        }

        val IS_WINDOWS: Boolean = System.getProperty("os.name").startsWith("Windows")

        private fun startOf(process: ProcessHandle): Long =
            process.info().startInstant().map { it.toEpochMilli() }.orElse(-1)
    }
}
