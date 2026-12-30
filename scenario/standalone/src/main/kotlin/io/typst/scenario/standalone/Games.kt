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
import io.typst.spigradle.core.InstallLog
import io.typst.spigradle.core.YamlValue
import io.typst.spigradle.core.client.ClientCommand
import io.typst.spigradle.core.client.ClientGameDir
import io.typst.spigradle.core.client.ClientInstaller
import io.typst.spigradle.core.client.ClientLaunch
import io.typst.spigradle.core.replaceFileIfChanged
import io.typst.spigradle.core.server.PaperInstaller
import io.typst.spigradle.core.server.ServerAddress
import com.sun.management.OperatingSystemMXBean
import java.io.File
import java.io.IOException
import java.lang.management.ManagementFactory
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.time.Duration
import java.util.HexFormat
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.zip.ZipFile

/**
 * The server and the client that the scenarios of a [folder] play in. Everything about them is in its `.scenario`.
 *
 * @param cache what is downloaded, for all the folders
 */
internal class Games(folder: File, private val cache: File, private val log: InstallLog) {
    private val workspace = folder.resolve(".scenario")
    // the plugins that the server uses, in a folder of their own
    private val copies = workspace.resolve("plugins")
    private val server = GameProcess("server", workspace.resolve("server"))
    private val client = GameProcess("client", workspace.resolve("client"))

    private val lastArguments = workspace.resolve("arguments")

    val serverDir: File get() = server.dir
    val clientDir: File get() = client.dir

    /**
     * Runs [action] unless another program does so for the same folder: it could stop the games of a running scenario.
     */
    fun <A> exclusively(action: () -> A): A {
        workspace.mkdirs()
        workspace.resolve(".gitignore").writeText("*\n")
        val lock = workspace.resolve("lock").toPath()
        return FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
            val held = try {
                channel.tryLock()
            } catch (_: OverlappingFileLockException) {
                null // by this program
            }
            held ?: throw SetupException("Another scenario already plays in this folder. Wait until it ends")
            action()
        }
    }

    /**
     * Makes the games run with the [plugins], and the player be on the server. What already runs is kept if it fits.
     */
    fun start(arguments: Arguments, plugins: List<TestedPlugin>) {
        // for the process that watches the plugins
        val text = arguments.copy(target = null).toArgs().joinToString("\n")
        if (!lastArguments.isFile || lastArguments.readText() != text) lastArguments.writeText(text)
        val executor = Executors.newFixedThreadPool(2) { Thread(it).apply { isDaemon = true } }
        try {
            val tasks = ExecutorCompletionService<Unit>(executor)
            lateinit var address: ServerAddress
            lateinit var player: GameBridge
            tasks.submit { address = startServer(arguments, plugins) }
            tasks.submit { player = startClient(arguments) }
            // whichever fails first
            repeat(2) { tasks.take().get() }
            join(address.toString(), player::call) { log.progress("Joining the server") }
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        } finally {
            executor.shutdownNow()
        }
    }

    /**
     * @return whether any of them has been running
     */
    fun stop(): Boolean {
        if (!workspace.isDirectory) return false
        return exclusively {
            val hadServer = stopServer()
            // nobody prepares another one now
            server.dropPrepared()
            val hadClient = client.stop()
            hadServer || hadClient
        }
    }

    // it saves the world
    private fun stopServer(): Boolean = server.stop { it.call("command.run", mapOf("command" to "stop")) }

    private fun startServer(arguments: Arguments, plugins: List<TestedPlugin>): ServerAddress {
        val setup = describeServer(arguments, plugins)
        val running = server.find()
        if (running == null || !server.isStartedWith(setup)) {
            val jar = paperJar(arguments)
            // not the latest build each time: a server of another folder may run with this one
            if (!jar.isFile) PaperInstaller(arguments.version, log).install(jar.toPath())
            val command = ServerCache(jar, SERVER_OPTIONS).createCommand(isLate = hasPaperPlugin(plugins.map { it.jar }))
            val files = writePlugins(arguments, plugins)
            if (running != null) {
                log.progress("Restarting the server, since a plugin or the version of Minecraft has changed")
                // while the old one saves the world
                if (command != null) prepareServer(command)
                stopServer()
            } else {
                log.progress("Starting the server, which takes longer for the first time")
                if (command != null) prepareServer(command)
            }
            startServer(jar, files, setup)
            // only now: the old server has used them
            copies.listFiles().orEmpty().filter { it != files.first().parentFile }.forEach { it.deleteRecursively() }
        }
        val process = server.find() ?: throw SetupException("The server has stopped at once: see ${server.output}")
        val port = server.awaitReady(process).call("status")?.get("port")?.value
        return ServerAddress.find(server.dir, listOf("--port", port.toString()))
    }

    private fun describeServer(arguments: Arguments, plugins: List<TestedPlugin>): String = digest(
        listOf(arguments.version, digestBundled("scenario-paper.jar")) +
                plugins.map { "${it.name} ${it.mainClass} ${remember(it.jar) { jar -> digest(jar.readBytes()) }}" } +
                describeJars(server.dir.resolve("plugins"))
    )

    private fun startServer(jar: File, plugins: List<File>, setup: String) {
        val args = serverArgs(findPort(), plugins)
        if (server.startPrepared(args, setup) != null) return
        writeServerFiles()
        // where Paper unpacks and downloads the server of Mojang
        val launcher = listOf("-DbundlerRepoDir=${jar.parentFile.absolutePath}", "-jar", jar.absolutePath)
        server.start(listOf(java(isDetached = true)) + SERVER_OPTIONS + launcher + args, emptyMap(), setup)
    }

    private fun prepareServer(command: (File) -> List<String>, isNeeded: () -> Boolean = { true }) {
        writeServerFiles()
        // without the name of the file, which is always the same
        server.prepare(digest(command(File(""))), isNeeded, command)
    }

    /**
     * Prepares the next server as soon as a plugin is built, or deleted to be built, so it's done when a scenario needs it.
     * It never returns, and nobody notices if it can't be prepared: the next scenario does it.
     */
    fun watchPlugins() {
        val folder = workspace.parentFile
        var seen = emptyList<String>()
        while (true) {
            try {
                val builds = describeBuilds(folder)
                if (builds != seen) {
                    // the plugin of the running server is one of them at first
                    seen = builds
                    prepareNewServer(folder)
                }
            } catch (e: Exception) {
                log.debug("Couldn't prepare the next server", e)
            }
            Thread.sleep(WATCH_MS)
        }
    }

    private fun prepareNewServer(folder: File) {
        val arguments = readLastArguments() ?: return
        fun isNeeded() = server.find() != null && !isServerCurrent(folder, arguments)
        if (!isNeeded() || findFreeMemory() < NEEDED_MEMORY) return
        val command = ServerCache(paperJar(arguments), SERVER_OPTIONS).createCommand(isLate = false) ?: return
        // the new plugin may not be there yet, or be incomplete
        if (hasPaperPlugin(copies.listFiles().orEmpty().flatMap { listJars(it) })) return
        prepareServer(command, ::isNeeded)
    }

    private fun findFreeMemory(): Long {
        val linux = File("/proc/meminfo")
        return when {
            // Java doesn't count what the system would free for a program
            linux.isFile -> linux.readLines().firstOrNull { it.startsWith("MemAvailable:") }
                ?.filter { it.isDigit() }?.toLongOrNull()?.times(1024) ?: 0
            GameProcess.IS_WINDOWS -> (ManagementFactory.getOperatingSystemMXBean() as OperatingSystemMXBean).freeMemorySize
            else -> Long.MAX_VALUE
        }
    }

    private fun isServerCurrent(folder: File, arguments: Arguments): Boolean = try {
        server.isStartedWith(describeServer(arguments, TestedPlugin.find(folder, arguments)))
    } catch (_: SetupException) {
        false // it's being built
    } catch (_: IOException) {
        false
    }

    private fun describeBuilds(folder: File): List<String> {
        val named = readLastArguments()?.plugins.orEmpty().map { folder.resolve(it) }
        return named.map { "$it ${it.length()} ${it.lastModified()}" } +
                TestedPlugin.BUILD_FOLDERS.flatMap { describeJars(folder.resolve(it)) }
    }

    private fun readLastArguments(): Arguments? =
        if (!lastArguments.isFile) null else Arguments.parse(lastArguments.readLines().filter { it.isNotEmpty() })

    private fun writeServerFiles() {
        server.dir.mkdirs()
        server.dir.resolve("eula.txt").writeText("eula=true\n")
        val properties = server.dir.resolve("server.properties")
        if (!properties.exists()) {
            // the client plays without an account, so nobody else may join
            properties.writeText("online-mode=false\nserver-ip=127.0.0.1\nwhite-list=false\n")
        }
    }

    /**
     * Such a plugin may add to the registries, which a server that is prepared has already filled.
     */
    private fun hasPaperPlugin(plugins: List<File>): Boolean =
        (plugins + listJars(server.dir.resolve("plugins"))).any { jar ->
            try {
                ZipFile(jar).use { it.getEntry("paper-plugin.yml") != null }
            } catch (_: IOException) {
                true // the server tells what is wrong with it
            }
        }

    /**
     * Makes the next start of the server faster, in the background.
     */
    fun prepareNext(arguments: Arguments) {
        try {
            ServerCache(paperJar(arguments), SERVER_OPTIONS).make(::listClasses)
        } catch (e: Exception) {
            // the scenario has ended, and the server starts without it too
            log.debug("Couldn't make the cache of the server", e)
        }
    }

    /**
     * Writes the names of all the classes that the running server has loaded to [target].
     */
    private fun listClasses(target: File) {
        val path = target.invariantSeparatorsPath.replace("\"", "\\\"")
        // the lines are like `|--net.minecraft.server.Main/0x000001f4b54cff90 (intf)`, and the ones of lambdas have more slashes
        val code = """
            var path = java.nio.file.Path.of("$path");
            // not in the thread of the server, which goes on with its ticks
            new Thread(() -> {
                try {
                    var text = (String) java.lang.management.ManagementFactory.getPlatformMBeanServer().invoke(
                            new javax.management.ObjectName("com.sun.management:type=DiagnosticCommand"), "vmClassHierarchy",
                            new Object[]{new String[0]}, new String[]{String[].class.getName()});
                    var names = text.lines().map(it -> it.replaceFirst("^[| -]*", ""))
                            .filter(it -> it.matches("[^/]+/(null|0x\\p{XDigit}+)( .*)?"))
                            .map(it -> it.substring(0, it.indexOf('/'))).toList();
                    var temp = path.resolveSibling("classes.tmp");
                    java.nio.file.Files.write(temp, names);
                    java.nio.file.Files.move(temp, path);
                } catch (Exception e) {
                    e.printStackTrace();
                }
            }).start();
            return null;
        """.trimIndent()
        val answer = GameBridge.find(server.dir)?.call("java.execute", mapOf("code" to code, "id" to "classes", "timeoutMs" to 10_000))
        val end = System.nanoTime() + Duration.ofSeconds(10).toNanos()
        while (!target.isFile) {
            if (answer == null || System.nanoTime() > end) throw IOException("The server didn't list its classes")
            Thread.sleep(POLL_MS)
        }
    }

    private fun paperJar(arguments: Arguments): File = cache.resolve("paper/${arguments.version}/paper.jar")

    /**
     * Copies the plugins to where the server loads them from: on Windows, nobody can replace a jar that it uses, but the
     * user has to build the plugin while it runs. The ones that the user puts into the server are left alone.
     */
    private fun writePlugins(arguments: Arguments, plugins: List<TestedPlugin>): List<File> {
        // another one each time, since the old server may still run
        val dir = generateSequence(1) { it + 1 }.map { copies.resolve("$it") }.first { !it.exists() }
        dir.mkdirs()
        return plugins.mapIndexed { i, plugin ->
            dir.resolve("$i-${plugin.jar.name}").also { plugin.writeTo(it, arguments.version) }
        } + dir.resolve("scenario-paper.jar").apply { writeBytes(readBundled(name)) }
    }

    private fun startClient(arguments: Arguments): GameBridge {
        val loader = ClientInstaller.DEFAULT_FABRIC_LOADER_VERSION
        val clientCache = cache.resolve("client").toPath()
        val launchFile = clientCache.resolve("versions/${arguments.version}/launch-$loader.json")
        val mod = workspace.resolve("mods/scenario-fabric.jar")

        // null if it isn't installed: the file is written after everything else is downloaded
        fun createArgs(): List<String>? {
            val launch = try {
                remember(launchFile.toFile()) { ClientLaunch.parse(it.readText()) }
            } catch (_: Exception) {
                return null
            }
            // it would ask the user to sign in
            val jvmArgs = listOf("-Ddevauth.enabled=false")
            return ClientCommand.createArgs(launch, arguments.version, client.dir, mod, jvmArgs, arguments.isHidden)
        }

        fun describe(args: List<String>): String = digest(args + digestBundled("scenario-fabric.jar"))

        var args = createArgs()
        val running = client.find()
        if (args == null || running == null || !client.isStartedWith(describe(args))) {
            // a running client has all its files, and there are many to look at
            val installer = ClientInstaller(arguments.version, loader, clientCache, log)
            if (!installer.isInstalled(launchFile)) installer.install(launchFile)
            args = createArgs() ?: throw IllegalStateException("$launchFile wasn't written")
            log.progress(if (running != null) "Restarting the client" else "Starting the client")
            client.stop()
            ClientGameDir(client.dir).prepare()
            // the client has used it until now
            GameProcess.deleteFolder(mod)
            replaceFileIfChanged(mod.toPath(), readBundled("scenario-fabric.jar"))
            val argsFile = client.dir.resolve("client.args")
            if (!ClientCommand.writeArgsFile(argsFile, args)) {
                log.warn("The client may not start: Java can't read some characters in the path of this folder or your home directory")
            }
            client.start(
                listOf(java(isDetached = true), "@${argsFile.absolutePath}"),
                ClientCommand.createEnvironment(arguments.isHidden), describe(args),
            )
        }
        val process = client.find() ?: throw SetupException("The client has stopped at once: see ${client.output}")
        return client.awaitReady(process)
    }

    companion object {
        private const val POLL_MS = 20L
        private const val WATCH_MS = 250L

        // the server that is prepared takes a third of it, and the build may still run
        private const val NEEDED_MEMORY = 3L shl 30

        private val SERVER_OPTIONS = listOf(
            "-Xmx2G", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
            // it has no terminal, and takes a while to find that out
            "-Dterminal.jline=false",
            ClientCommand.FAST_COMPILER_OPTION,
        )

        fun serverArgs(port: Int, plugins: List<File>): List<String> =
            listOf("nogui", "--port", port.toString()) + plugins.map { "--add-plugin=${it.absolutePath}" }

        fun findPort(): Int = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }

        /**
         * The Java that runs this program, which the games run with too.
         *
         * @param isDetached whether it goes on after this program has ended
         */
        fun java(isDetached: Boolean = false): String {
            val bin = File(System.getProperty("java.home"), "bin")
            // `java` would end with the console window of this program, or with Ctrl+C in it
            return bin.resolve("javaw.exe").takeIf { isDetached && it.isFile }?.path ?: bin.resolve("java").path
        }

        /**
         * Joins the server, unless the player is there. It also returns if something else has to happen first, since the
         * scenario may be about it, and tells the user otherwise: the server asks something, or refuses the player.
         *
         * @param call calls a method of the client, see [GameBridge.call]
         */
        fun join(
            address: String,
            call: (String, Map<String, Any?>) -> YamlValue?,
            timeout: Duration = Duration.ofSeconds(60),
            onJoin: () -> Unit,
        ) {
            val end = System.nanoTime() + timeout.toNanos()
            var isJoining = false
            while (System.nanoTime() < end) {
                val status = call("status", emptyMap()) ?: YamlValue(null)
                if (status.get("inWorld").value == true || status.get("question").value != null) return
                if (isJoining) {
                    if (status.get("disconnected").value != null) return
                } else if (call("server.join", mapOf("address" to address)) != null) {
                    isJoining = true
                    onJoin()
                }
                Thread.sleep(POLL_MS)
            }
        }

        /**
         * What tells whether the user has changed the plugins in [dir], which is quicker than reading them.
         */
        internal fun describeJars(dir: File): List<String> =
            listJars(dir).map { "${it.name} ${it.length()} ${it.lastModified()}" }.sorted()

        private fun listJars(dir: File): List<File> =
            dir.listFiles { file -> file.isFile && file.extension == "jar" }.orEmpty().toList()

        // what was read from the files, with when they were written: this process may run many scenarios
        private val remembered = ConcurrentHashMap<File, Pair<List<Long>, Any>>()
        private val bundledDigests = ConcurrentHashMap<String, String>()

        /**
         * @param read is called again if the file has changed. Always the same for a [file]
         */
        @Suppress("UNCHECKED_CAST")
        private fun <A : Any> remember(file: File, read: (File) -> A): A {
            val version = listOf(file.lastModified(), file.length())
            return remembered.compute(file) { _, old -> old?.takeIf { it.first == version } ?: (version to read(file)) }!!.second as A
        }

        private fun digestBundled(name: String): String = bundledDigests.computeIfAbsent(name) { digest(readBundled(it)) }

        fun readBundled(name: String): ByteArray =
            Games::class.java.getResourceAsStream("/scenario/$name")?.use { it.readBytes() }
                ?: throw IllegalStateException("This build of scenario.jar doesn't contain $name")

        fun digest(bytes: ByteArray): String =
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

        fun digest(parts: List<String>): String = digest(parts.joinToString("\n").toByteArray())
    }
}
