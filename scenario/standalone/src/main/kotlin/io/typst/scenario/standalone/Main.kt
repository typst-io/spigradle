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

private const val MINIMUM_JAVA_VERSION = 25

// like the verdict of a scenario that couldn't run
private const val EXIT_ERROR = 3

// what the launcher of the SDK takes for: this process can't run it, but a new one can
private const val DECLINED = -1

/**
 * Called by the `Launcher` of the SDK, in a process of its own or in the one that runs several commands.
 *
 * @return the exit code
 */
fun run(args: Array<String>): Int {
    val home = File(System.getProperty("user.home"), ".scenario")
    val eula = Eula(home.resolve("eula.txt"), System.`in`, Eula.hasTerminal())
    // the one that runs several can't ask the user
    if (System.getProperty("scenario.runner") != null && !eula.isAccepted) return DECLINED
    return Command(File("").absoluteFile, home.resolve("cache"), eula, System.out).run(args.toList())
}

/**
 * Called by the `Runner` of the SDK, in the folder of the scenarios.
 */
fun watch() {
    val games = Games(File("").absoluteFile, File(System.getProperty("user.home"), ".scenario/cache"), ConsoleLog)
    Thread(games::watchPlugins, "plugin-watcher").apply { isDaemon = true }.start()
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
        val arguments = Arguments.parse(args)
        val target = arguments.target
        when {
            target == null || target == Arguments.HELP -> {
                out.println(Arguments.USAGE)
                // the way to agree before running the code from the standard input
                if (args.isEmpty() && !eula.isAccepted) {
                    eula.require(arguments)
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

            else -> play(target, arguments)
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

    private fun play(target: String, arguments: Arguments): Int {
        // before the games start, which takes a while
        requireJava()
        if (target != "-" && !folder.resolve(target).exists()) {
            throw SetupException("There is no file or folder ${folder.resolve(target)}\n\n${Arguments.USAGE}")
        }
        val plugins = TestedPlugin.find(folder, arguments)
        eula.require(arguments)
        ConsoleLog.progress(describe(plugins))
        return games.exclusively {
            games.start(arguments, plugins)
            runScenario(target, plugins).also { games.prepareNext(arguments) }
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

    private fun runScenario(target: String, plugins: List<TestedPlugin>): Int {
        System.setProperty("scenario.server", games.serverDir.path)
        System.setProperty("scenario.clients", games.clientDir.path)
        plugins.singleOrNull()?.let { System.setProperty("scenario.plugin", it.name) }
        // it's in the same jar, but needs a newer Java than this module
        val sdk = Class.forName("io.typst.scenario.Main").getMethod("run", Array<String>::class.java)
        return sdk.invoke(null, arrayOf(target)) as Int
    }
}

internal object ConsoleLog : InstallLog {
    override fun progress(message: String) = System.err.println(message)

    override fun warn(message: String) = System.err.println(message)

    override fun debug(message: String, cause: Throwable?) = Unit
}
