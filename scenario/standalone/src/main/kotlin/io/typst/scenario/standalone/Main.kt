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

import io.typst.spigradle.core.InstallLog
import java.io.File
import java.io.IOException
import java.io.PrintStream
import kotlin.system.exitProcess

private const val MINIMUM_JAVA_VERSION = 25

// like the verdict of a scenario that couldn't run
private const val EXIT_ERROR = 3

private val USAGE = """
    Usage: java -jar scenario.jar <file.java> | <folder> | - | guide | stop
      -      runs the code from the standard input
      guide  prints how to write a scenario, with all the functions: read it first if you are an AI
      stop   stops the server and the client, which go on running after a scenario

    The first run downloads the games. ${Config.FILE_NAME} in the current folder is optional, and can have:
      plugin=build/libs/Shop.jar the plugin to test, several with a comma; else the only one in build/libs or target
      version=${Config.DEFAULT_VERSION}             the version of Minecraft
      hidden=false               shows the window of the client
""".trimIndent()

fun main(args: Array<String>) {
    val home = File(System.getProperty("user.home"), ".scenario")
    val eula = Eula(home.resolve("eula.txt"), System.`in`, Eula.hasTerminal())
    val command = Command(File("").absoluteFile, home.resolve("cache"), eula, System.out)
    val exitCode = command.run(args.toList())
    System.out.flush()
    exitProcess(exitCode)
}

/**
 * @param folder where the scenarios run
 * @param cache what is downloaded, for all the folders
 * @param out where the verdict goes to; the progress goes to the standard error
 */
internal class Command(private val folder: File, cache: File, private val eula: Eula, private val out: PrintStream) {
    private val games = Games(folder, cache, ConsoleLog)

    /**
     * @return the exit code
     */
    fun run(args: List<String>): Int = try {
        val target = args.singleOrNull()
        when {
            target == null || target == "--help" -> {
                out.println(USAGE)
                // the way to agree before running the code from the standard input
                if (target == null && args.isEmpty() && !eula.isAccepted) {
                    eula.require(null)
                    0
                } else if (target == null) EXIT_ERROR else 0
            }

            target == "guide" && !folder.resolve(target).exists() -> {
                out.println(Guide.read())
                0
            }

            target == "stop" && !folder.resolve(target).exists() -> {
                out.println(if (games.stop()) "Stopped the games" else "No game is running")
                0
            }

            else -> play(target)
        }
    } catch (e: SetupException) {
        fail(e.message.orEmpty())
    } catch (e: IOException) {
        fail("Couldn't set up the games: $e")
    } catch (e: IllegalStateException) {
        // what core throws, e.g. if a download is broken
        fail("Couldn't set up the games: ${e.message}")
    } catch (e: RuntimeException) {
        // e.g. an answer that isn't JSON. Java would end with 1, like a scenario that has failed
        e.printStackTrace()
        fail("Couldn't set up the games: $e")
    }

    private fun fail(message: String): Int {
        out.println("ERROR  $message")
        return EXIT_ERROR
    }

    private fun play(target: String): Int {
        // before the games start, which takes a while
        requireJava()
        if (target != "-" && !folder.resolve(target).exists()) {
            throw SetupException("There is no file or folder ${folder.resolve(target)}\n\n$USAGE")
        }
        val config = Config.read(folder)
        val plugins = TestedPlugin.find(folder, config)
        eula.require(target)
        ConsoleLog.progress(describe(plugins))
        return games.exclusively {
            games.start(config, plugins)
            runScenario(target, plugins)
        }
    }

    private fun describe(plugins: List<TestedPlugin>): String {
        if (plugins.isEmpty()) return "No plugin is in build/libs or target, so the server has none"
        return "Testing " + plugins.joinToString(", ") {
            it.name + if (it.mainClass == null) "" else
                " (${it.jar.name} has no plugin.yml, so it's loaded without its commands, permissions and dependencies)"
        }
    }

    private fun requireJava() {
        val version = Runtime.version().feature()
        if (version < MINIMUM_JAVA_VERSION) {
            throw SetupException("Java $MINIMUM_JAVA_VERSION or higher is needed, but this is $version: ${System.getProperty("java.home")}")
        }
        if (!ModuleLayer.boot().findModule("jdk.compiler").isPresent) {
            throw SetupException("A JDK is needed, but this Java has no compiler: ${System.getProperty("java.home")}")
        }
    }

    /**
     * Runs it in a JVM of its own, like the SDK does with each file of a folder: these get the same options then.
     */
    private fun runScenario(target: String, plugins: List<TestedPlugin>): Int {
        val command = listOfNotNull(
            Games.java(), "-XX:TieredStopAtLevel=1", "-XX:+UseSerialGC",
            "-Dscenario.server=${games.serverDir}", "-Dscenario.clients=${games.clientDir}",
            plugins.singleOrNull()?.let { "-Dscenario.plugin=${it.name}" },
            "-cp", System.getProperty("java.class.path"), "io.typst.scenario.Main", target,
        )
        return ProcessBuilder(command).directory(folder).inheritIO().start().waitFor()
    }
}

internal object ConsoleLog : InstallLog {
    override fun progress(message: String) = System.err.println(message)

    override fun warn(message: String) = System.err.println(message)

    override fun debug(message: String, cause: Throwable?) = Unit
}
