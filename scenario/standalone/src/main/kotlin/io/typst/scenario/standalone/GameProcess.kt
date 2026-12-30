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
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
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
    // two, since the next game starts while the old one still writes into its own
    private val outputs: List<File> = listOf("", "-2").map { dir.resolveSibling("${dir.name}$it.log") }

    // which process it is, and what it was started with
    private val state: File = dir.resolveSibling("${dir.name}.process")

    // the same of the process that is prepared to be the next one, and the file with the arguments that it waits for
    private val nextState: File = dir.resolveSibling("${dir.name}-next.process")
    private val order: File = dir.resolveSibling("${dir.name}-next.start")

    /**
     * What the game prints. Its own log is in [dir], but it's written later, and not if the game can't start.
     */
    val output: File get() = readState(state)?.getProperty("output")?.let { dir.resolveSibling(it) } ?: outputs.first()

    /**
     * The process that was started last, or null if it has ended.
     */
    fun find(): ProcessHandle? = find(state)

    private fun find(state: File): ProcessHandle? {
        val properties = readState(state) ?: return null
        val pid = properties.getProperty("pid")?.toLongOrNull() ?: return null
        val startedAt = properties.getProperty("startedAt")?.toLongOrNull() ?: return null
        // the pid may belong to another program by now
        return ProcessHandle.of(pid).orElse(null)?.takeIf { it.isAlive && startOf(it) == startedAt }
    }

    /**
     * @return whether the running game was started with the same [setup]
     */
    fun isStartedWith(setup: String): Boolean = find() != null && readState(state)?.getProperty("setup") == setup

    /**
     * @param setup tells whether the game has to be restarted, see [isStartedWith]
     */
    fun start(command: List<String>, environment: Map<String, String>, setup: String): ProcessHandle =
        start(command, environment, setup, state, outputs.first { it != outputOf(nextState) })

    private fun start(
        command: List<String>, environment: Map<String, String>, setup: String, state: File, output: File,
    ): ProcessHandle {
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
        writeState(state, handle, setup, output)
        return handle
    }

    /**
     * Starts a process that only becomes the game with [startPrepared], unless one is there with the same [setup]. The game
     * may still run meanwhile.
     *
     * @param command gets the file that will have the arguments of the game, one in each line
     * @param isNeeded is asked while no other process can change whether the game runs with something else
     */
    fun prepare(setup: String, isNeeded: () -> Boolean = { true }, command: (File) -> List<String>) = lockNext {
        if (find(nextState) != null && readState(nextState)?.getProperty("setup") == setup || !isNeeded()) return@lockNext
        deletePrepared()
        start(command(order), emptyMap(), setup, nextState, outputs.first { it != outputOf(state) })
    }

    /**
     * Ends the process of [prepare], if there is one.
     */
    fun dropPrepared() = lockNext { deletePrepared() }

    private fun deletePrepared() {
        find(nextState)?.let { kill(it) }
        nextState.delete()
        order.delete()
    }

    // a command and the process that watches the plugins do it at the same time
    private fun <A> lockNext(action: () -> A): A = synchronized(NEXT_LOCK) {
        dir.absoluteFile.parentFile.mkdirs()
        val lock = dir.resolveSibling("${dir.name}-next.lock").toPath()
        FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE).use {
            it.lock()
            action()
        }
    }

    /**
     * Makes the process of [prepare] the game, once the old one has ended.
     *
     * @return null if there is none, or if it has ended since the game can't be started like that
     */
    fun startPrepared(args: List<String>, setup: String): ProcessHandle? = lockNext {
        val process = find(nextState) ?: return@lockNext null
        val output = outputOf(nextState) ?: return@lockNext null
        val temp = order.resolveSibling("${order.name}.tmp")
        temp.writeText(args.joinToString("\n"))
        Files.move(temp.toPath(), order.toPath(), StandardCopyOption.ATOMIC_MOVE)
        // it deletes the file, which it may only see when it has finished preparing
        while (order.exists()) {
            if (!process.isAlive) {
                deletePrepared()
                return@lockNext null
            }
            Thread.sleep(5)
        }
        writeState(state, process, setup, output)
        nextState.delete()
        process
    }

    // null if no process writes into it
    private fun outputOf(state: File): File? =
        if (find(state) == null) null else readState(state)?.getProperty("output")?.let { dir.resolveSibling(it) }

    private fun writeState(state: File, process: ProcessHandle, setup: String, output: File) {
        val properties = Properties()
        properties["pid"] = process.pid().toString()
        properties["startedAt"] = startOf(process).toString()
        properties["setup"] = setup
        properties["output"] = output.name
        state.outputStream().use { properties.store(it, null) }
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
            Thread.sleep(POLL_MS)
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
        kill(process)
        return true
    }

    private fun kill(process: ProcessHandle) {
        process.destroyForcibly()
        if (!awaitExit(process, 10)) throw SetupException("The $name (pid ${process.pid()}) can't be stopped")
    }

    private fun awaitExit(process: ProcessHandle, seconds: Long): Boolean = try {
        process.onExit().get(seconds, TimeUnit.SECONDS)
        true
    } catch (_: TimeoutException) {
        false
    }

    private fun readState(state: File): Properties? =
        if (!state.isFile) null else Properties().apply { state.inputStream().use { load(it) } }

    companion object {
        private const val POLL_MS = 20L
        private val NEXT_LOCK = Any()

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
