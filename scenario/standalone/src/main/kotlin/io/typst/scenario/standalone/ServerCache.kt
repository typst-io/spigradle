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

import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.StandardOpenOption
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * The classes of the server as the JVM has them in its memory, and which code runs often: a server starts more than twice as
 * fast with it. A server that nobody sees makes it once for each version of Paper and Java, see `ServerTraining`.
 *
 * Without it, or if it can't be made, the server starts like everywhere else.
 *
 * @param jar the one of Paper
 * @param options what the JVM of each server gets
 */
internal class ServerCache(private val jar: File, private val options: List<String>) {
    private val dir: File = jar.absoluteFile.parentFile
    private val bootJar: File by lazy {
        val bytes = Games.readBundled("scenario-boot.jar")
        dir.resolve("boot-${Games.digest(bytes).take(KEY_LENGTH)}.jar").also { if (!it.isFile) writeAtOnce(it, bytes) }
    }

    /**
     * How to start the server, or null if there is no cache yet.
     *
     * @param isLate whether it has to know its plugins from the start on, see `ServerBoot`
     */
    fun createCommand(isLate: Boolean): ((File) -> List<String>)? {
        val files = PaperFiles.find(jar) ?: return null
        val cache = find(files) ?: return null
        return { order ->
            createCommand(files, listOf("-XX:AOTCache=$cache"), "ServerBoot") +
                    listOf(files.mainClass, order.path, if (isLate) "late" else "early")
        }
    }

    /**
     * Makes the cache for the next servers in the background, unless it's there. It takes about a minute.
     *
     * @param listClasses writes the names of the classes that the server needs once someone plays on it
     */
    fun make(listClasses: (File) -> Unit) {
        if (jar in complete) return
        val files = PaperFiles.find(jar) ?: return
        if (find(files) != null) {
            complete += jar
            return
        }
        exclusively {
            val training = training(files)
            val attempts = attempts(files)
            if (training.find() != null) return@exclusively
            // what a training leaves that has failed, about 200 MB
            made(files).resolveSibling("${made(files).name}.config").delete()
            if (attempts >= MAX_ATTEMPTS) return@exclusively
            GameProcess.deleteFolder(training.dir)
            training.dir.mkdirs()
            training.dir.resolveSibling("attempts").writeText("${attempts + 1}")
            training.dir.resolve("eula.txt").writeText("eula=true\n")
            training.dir.resolve("server.properties").writeText(
                "online-mode=false\nserver-ip=127.0.0.1\nlevel-type=minecraft\\:flat\ngenerate-structures=false\nview-distance=4\n"
            )
            val plugin = training.dir.resolveSibling("scenario-paper.jar").apply { writeBytes(Games.readBundled(name)) }
            val classes = training.dir.resolveSibling("classes.txt")
            listClasses(classes)
            // on Windows, it does so itself
            val nice = if (GameProcess.IS_WINDOWS) emptyList() else listOf("nice", "-n", "10")
            val output = listOf("-XX:AOTCacheOutput=${made(files)}", "-Dscenario.classes=$classes")
            training.start(
                nice + createCommand(files, (if (attempts == 0) emptyList() else WITHOUT_LAMBDAS) + output, "ServerTraining") +
                        listOf(files.mainClass, training.dir.resolveSibling("start").path, "early") +
                        Games.serverArgs(Games.findPort(), listOf(plugin)),
                emptyMap(), "",
            )
        }
    }

    // neither option is one that the cache has to agree with
    private fun createCommand(files: PaperFiles, more: List<String>, main: String): List<String> =
        listOf(Games.java(isDetached = true)) + options + files.options + more +
                listOf("-cp", createClassPath(files), "io.typst.scenario.boot.$main")

    private fun createClassPath(files: PaperFiles): String =
        (files.classPath + bootJar).joinToString(File.pathSeparator) { it.absolutePath }

    private fun find(files: PaperFiles): File? {
        val file = file(files)
        if (!file.isFile) {
            exclusively { if (!file.isFile) adopt(files) }
            if (!file.isFile) return null
        }
        // the ones that aren't used are deleted
        file.setLastModified(System.currentTimeMillis())
        return file
    }

    /**
     * Takes the cache of a training that has ended.
     */
    private fun adopt(files: PaperFiles) {
        val made = made(files)
        val training = training(files)
        if (!made.isFile || training.find() != null) return
        if (!isUsable(files, made)) {
            made.delete()
            return
        }
        val now = System.currentTimeMillis()
        dir.listFiles().orEmpty()
            .filter { it.name.startsWith("server-") || it.name.startsWith("training-") }
            .filter { it != training.dir.parentFile && now - it.lastModified() > MAX_AGE.toMillis() }
            .forEach { it.deleteRecursively() }
        if (made.renameTo(file(files))) training.dir.parentFile.deleteRecursively()
    }

    /**
     * It's incomplete if the computer was turned off while it was written.
     */
    private fun isUsable(files: PaperFiles, cache: File): Boolean {
        val command = listOf(Games.java()) + options + files.options +
                listOf("-XX:AOTCache=$cache", "-XX:AOTMode=on", "-cp", createClassPath(files), "-version")
        val process = ProcessBuilder(command).redirectErrorStream(true)
            .redirectOutput(cache.resolveSibling("check.log")).start()
        process.outputStream.close()
        if (!process.waitFor(CHECK_SECONDS, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            return false
        }
        return process.exitValue() == 0
    }

    private fun key(files: PaperFiles): String = Games.digest(
        options + files.options + files.mainClass +
                // the JVM refuses the cache if a jar has another date than when it was made
                (files.classPath + bootJar).map { "$it ${it.length()} ${it.lastModified()}" } +
                listOf("java.home", "java.vm.vendor", "java.vm.version").map { System.getProperty(it) }
    ).take(KEY_LENGTH)

    private fun file(files: PaperFiles): File = dir.resolve("server-${key(files)}.aot")

    private fun training(files: PaperFiles): GameProcess =
        GameProcess("server", dir.resolve("training-${key(files)}/server"))

    private fun made(files: PaperFiles): File = training(files).dir.resolveSibling("server.aot")

    private fun attempts(files: PaperFiles): Int = try {
        training(files).dir.resolveSibling("attempts").readText().trim().toIntOrNull() ?: 0
    } catch (_: IOException) {
        0
    }

    /**
     * Does nothing if another folder does the same.
     */
    private fun exclusively(action: () -> Unit) {
        FileChannel.open(dir.resolve("training.lock").toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE).use {
            val lock = try {
                it.tryLock()
            } catch (_: OverlappingFileLockException) {
                null
            }
            if (lock != null) action()
        }
    }

    private fun writeAtOnce(file: File, bytes: ByteArray) {
        val temp = File.createTempFile("boot", ".tmp", file.parentFile)
        temp.writeBytes(bytes)
        // another folder may have written the same one
        if (!temp.renameTo(file)) temp.delete()
    }

    private companion object {
        const val KEY_LENGTH = 12
        const val MAX_ATTEMPTS = 3
        const val CHECK_SECONDS = 60L

        // the JVM writes no cache if the code has too many types of methods, see `ServerTraining`. A server starts a second
        // slower without them
        val WITHOUT_LAMBDAS = listOf("-XX:+UnlockDiagnosticVMOptions", "-XX:-AOTInvokeDynamicLinking")
        val MAX_AGE: Duration = Duration.ofDays(30)

        // the ones that have a cache: this process may run many scenarios, and looking for it takes 20 ms
        val complete: MutableSet<File> = ConcurrentHashMap.newKeySet()
    }
}
