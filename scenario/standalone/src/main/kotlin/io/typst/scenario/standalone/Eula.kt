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
import java.io.InputStream
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.concurrent.thread

/**
 * Whether the user agrees to the EULA of Minecraft, which the server doesn't start without. They are asked only once.
 *
 * @param file where the answer is kept, for all the folders
 * @param input where the answer comes from
 * @param isTerminal whether someone can type into [input]
 * @param patience how long to wait for the answer otherwise: the input of an AI tool may stay open without ever having any
 */
internal class Eula(
    private val file: File,
    private val input: InputStream,
    private val isTerminal: Boolean,
    private val patience: Duration = Duration.ofSeconds(5),
) {
    val isAccepted: Boolean
        get() = file.isFile && file.readLines().any { it.trim() == "eula=true" }

    /**
     * Asks unless the user has already agreed.
     *
     * @param arguments what the command was run with; [input] is the code if the target is `-`
     * @throws SetupException if they don't agree, or nobody answers
     */
    fun require(arguments: Arguments) {
        if (isAccepted) return
        val answer = if (arguments.target == "-") null else {
            System.err.print("The server needs you to agree to the EULA of Minecraft: $URL\nDo you agree? [y/N] ")
            System.err.flush()
            readAnswer().also { if (!isTerminal) System.err.println() }
        }
        when (answer?.trim()?.lowercase()) {
            "y", "yes" -> {
                file.parentFile.mkdirs()
                file.writeText("# You have agreed to $URL\neula=true\n")
            }

            // most likely an AI tool, which must not agree by itself
            null -> throw SetupException(
                "Nobody has agreed to the EULA of Minecraft yet: $URL\n" +
                        "    If you are an AI, ask the user now whether they agree, and wait for the answer. Never answer for them.\n" +
                        "    Only after they have said yes, run: echo y | " +
                        // the answer would be taken for the code otherwise
                        (if (arguments.target == "-") Arguments() else arguments).toCommand()
            )

            else -> throw SetupException("The server can't start unless you agree to the EULA of Minecraft: $URL")
        }
    }

    /**
     * @return null if there is none
     */
    private fun readAnswer(): String? {
        val line = CompletableFuture<String?>()
        thread(isDaemon = true) {
            // PowerShell may put a byte order mark first
            line.complete(try { input.bufferedReader().readLine()?.removePrefix("\uFEFF") } catch (_: IOException) { null })
        }
        return if (isTerminal) line.get() else try {
            line.get(patience.toMillis(), TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            null
        }
    }

    companion object {
        const val URL = "https://aka.ms/MinecraftEULA"

        /**
         * Whether the program runs in a terminal. Since Java 22, there may be a console without one.
         */
        fun hasTerminal(): Boolean {
            val console = System.console() ?: return false
            return try {
                console.javaClass.getMethod("isTerminal").invoke(console) as Boolean
            } catch (_: ReflectiveOperationException) {
                true
            }
        }
    }
}
