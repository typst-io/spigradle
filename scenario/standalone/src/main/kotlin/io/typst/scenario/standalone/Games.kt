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
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.time.Duration
import java.util.HexFormat
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors

/**
 * The server and the client that the scenarios of a [folder] play in. Everything about them is in its `.scenario`.
 *
 * @param cache what is downloaded, for all the folders
 */
internal class Games(folder: File, private val cache: File, private val log: InstallLog) {
    private val workspace = folder.resolve(".scenario")
    private val server = GameProcess("server", workspace.resolve("server"))
    private val client = GameProcess("client", workspace.resolve("client"))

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
    fun start(config: Config, plugins: List<TestedPlugin>) {
        val executor = Executors.newFixedThreadPool(2) { Thread(it).apply { isDaemon = true } }
        try {
            val tasks = ExecutorCompletionService<Unit>(executor)
            lateinit var address: ServerAddress
            lateinit var player: GameBridge
            tasks.submit { address = startServer(config, plugins) }
            tasks.submit { player = startClient(config) }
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
            val hadClient = client.stop()
            hadServer || hadClient
        }
    }

    // it saves the world
    private fun stopServer(): Boolean = server.stop { it.call("command.run", mapOf("command" to "stop")) }

    private fun startServer(config: Config, plugins: List<TestedPlugin>): ServerAddress {
        val helper = readBundled("scenario-paper.jar")
        val setup = digest(
            listOf(config.version, digest(helper)) + plugins.map { "${it.name} ${it.mainClass} ${digest(it.jar.readBytes())}" } +
                    describeJars(server.dir.resolve("plugins"))
        )
        val running = server.find()
        if (running == null || !server.isStartedWith(setup)) {
            val jar = cache.resolve("paper/${config.version}/paper.jar")
            // not the latest build each time: a server of another folder may run with this one
            if (!jar.isFile) PaperInstaller(config.version, log).install(jar.toPath())
            if (running != null) {
                log.progress("Restarting the server, since a plugin or ${Config.FILE_NAME} has changed")
                stopServer()
            } else {
                log.progress("Starting the server, which takes longer for the first time")
            }
            startServer(jar, writePlugins(config, plugins, helper), setup)
        }
        val process = server.find() ?: throw SetupException("The server has stopped at once: see ${server.output}")
        val port = server.awaitReady(process).call("status")?.get("port")?.value
        return ServerAddress.find(server.dir, listOf("--port", port.toString()))
    }

    private fun startServer(jar: File, plugins: List<File>, setup: String) {
        server.dir.mkdirs()
        server.dir.resolve("eula.txt").writeText("eula=true\n")
        val properties = server.dir.resolve("server.properties")
        if (!properties.exists()) {
            // the client plays without an account, so nobody else may join
            properties.writeText("online-mode=false\nserver-ip=127.0.0.1\nwhite-list=false\n")
        }
        val port = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        server.start(
            listOf(
                java(isDetached = true), "-Xmx2G", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                // where Paper unpacks and downloads the server of Mojang
                "-DbundlerRepoDir=${jar.parentFile.absolutePath}",
                "-jar", jar.absolutePath, "nogui", "--port", port.toString(),
            ) + plugins.map { "--add-plugin=${it.absolutePath}" },
            emptyMap(), setup,
        )
    }

    /**
     * Copies the plugins to where the server loads them from: on Windows, nobody can replace a jar that it uses, but the
     * user has to build the plugin while it runs. The ones that the user puts into the server are left alone.
     */
    private fun writePlugins(config: Config, plugins: List<TestedPlugin>, helper: ByteArray): List<File> {
        val dir = workspace.resolve("plugins")
        GameProcess.deleteFolder(dir)
        dir.mkdirs()
        val copies = plugins.mapIndexed { i, plugin -> dir.resolve("$i-${plugin.jar.name}").also { plugin.writeTo(it, config.version) } }
        return copies + dir.resolve("scenario-paper.jar").apply { writeBytes(helper) }
    }

    private fun startClient(config: Config): GameBridge {
        val loader = ClientInstaller.DEFAULT_FABRIC_LOADER_VERSION
        val clientCache = cache.resolve("client").toPath()
        val launchFile = clientCache.resolve("versions/${config.version}/launch-$loader.json")
        val installer = ClientInstaller(config.version, loader, clientCache, log)
        if (!installer.isInstalled(launchFile)) installer.install(launchFile)

        val helper = readBundled("scenario-fabric.jar")
        val mod = workspace.resolve("mods/scenario-fabric.jar")
        val args = ClientCommand.createArgs(
            ClientLaunch.parse(launchFile.toFile().readText()), config.version, client.dir, mod,
            // it would ask the user to sign in
            listOf("-Ddevauth.enabled=false"),
            config.isHidden,
        )
        val setup = digest(args + digest(helper))
        val running = client.find()
        if (running == null || !client.isStartedWith(setup)) {
            log.progress(if (running != null) "Restarting the client" else "Starting the client")
            client.stop()
            ClientGameDir(client.dir).prepare()
            replaceFileIfChanged(mod.toPath(), helper)
            val argsFile = client.dir.resolve("client.args")
            if (!ClientCommand.writeArgsFile(argsFile, args)) {
                log.warn("The client may not start: Java can't read some characters in the path of this folder or your home directory")
            }
            client.start(
                listOf(java(isDetached = true), "@${argsFile.absolutePath}"),
                ClientCommand.createEnvironment(config.isHidden), setup,
            )
        }
        val process = client.find() ?: throw SetupException("The client has stopped at once: see ${client.output}")
        return client.awaitReady(process)
    }

    companion object {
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
                Thread.sleep(100)
            }
        }

        /**
         * What tells whether the user has changed the plugins in [dir], which is quicker than reading them.
         */
        internal fun describeJars(dir: File): List<String> =
            dir.listFiles { file -> file.isFile && file.extension == "jar" }.orEmpty()
                .map { "${it.name} ${it.length()} ${it.lastModified()}" }.sorted()

        private fun readBundled(name: String): ByteArray =
            Games::class.java.getResourceAsStream("/scenario/$name")?.use { it.readBytes() }
                ?: throw IllegalStateException("This build of scenario.jar doesn't contain $name")

        private fun digest(bytes: ByteArray): String =
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

        private fun digest(parts: List<String>): String = digest(parts.joinToString("\n").toByteArray())
    }
}
