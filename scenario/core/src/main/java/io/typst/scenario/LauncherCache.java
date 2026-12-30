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

package io.typst.scenario;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Makes the cache that the JVM starts the {@link Launcher} with. It only has what a command needs to ask the {@link Runner}:
 * with the compiler too, it would take longer to load than it saves.
 */
public final class LauncherCache {
    private static final int TIMEOUT_MS = 30_000;

    private LauncherCache() {
    }

    /**
     * Runs a command as it will be run, and answers it.
     *
     * @param args the folder with {@code sdk.jar} and {@code options}, as it's written in the command. It gets {@code sdk.aot}
     */
    public static void main(String[] args) throws IOException, InterruptedException {
        String folder = args[0];
        Path file = Path.of(folder, Launcher.FILE_NAME);
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByAddress(new byte[]{127, 0, 0, 1}))) {
            server.setSoTimeout(TIMEOUT_MS);
            Files.writeString(file, server.getLocalPort() + "\n-\n" + Launcher.identity(new File(folder, "sdk.jar")) + "\n");
            Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-XX:VMOptionsFile=" + folder + "/options", "-XX:AOTCacheOutput=" + folder + "/sdk.aot",
                    "-jar", folder + "/sdk.jar", "-").redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.INHERIT).start();
            process.getOutputStream().close();
            // it doesn't connect if the JVM can't start
            process.onExit().thenRun(() -> close(server));
            try (Socket socket = server.accept()) {
                answer(socket);
            } catch (IOException ignored) {
                // there is no cache then, and the JVM has printed why
            }
            process.waitFor();
        } finally {
            Files.deleteIfExists(file);
        }
    }

    private static void answer(Socket socket) throws IOException {
        // the token, which is the first thing of the request
        new DataInputStream(socket.getInputStream()).readUTF();
        DataOutputStream out = new DataOutputStream(socket.getOutputStream());
        byte[] text = "The cache was made\n".getBytes(StandardCharsets.UTF_8);
        out.writeByte(Launcher.ACCEPTED);
        out.writeByte(Launcher.OUT);
        out.writeInt(text.length);
        out.write(text);
        out.writeByte(Launcher.EXIT);
        out.writeInt(0);
        out.flush();
        // until it has read everything
        socket.getInputStream().readAllBytes();
    }

    private static void close(ServerSocket server) {
        try {
            server.close();
        } catch (IOException ignored) {
            // nobody waits for it anymore
        }
    }
}
