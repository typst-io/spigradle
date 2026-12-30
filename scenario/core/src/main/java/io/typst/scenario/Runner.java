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

import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.Charset;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

/**
 * A process that stays after a scenario, as long as the games run, and runs the next ones: Java has started there, and its
 * compiler is fast after some use. See {@link Launcher} for how it's asked.
 *
 * <p>Only scenarios that can't leave anything behind run in it, see {@link Leftovers}. The others get their own process.
 */
public final class Runner {
    private static final int LOOK_MS = 5000;
    private static final int REQUEST_TIMEOUT_MS = 5000;
    // the compiler is about as fast then as it gets
    private static final int WARM_UPS = 30;
    private static final String TYPICAL_SCENARIO = """
            var player = client("Player");
            server().command("clear Player");
            player.chat("/shop");
            check(player.screen().title(), "Shop");
            for (int i = 0; i < 3; i++) {
                player.hover(i);
                player.press("left_click");
            }
            eventually(() -> player.messages().contains("Bought"));
            eventually(seconds(1), () -> player.messages().stream().filter(it -> it.contains("a")).count(), 1);
            check(server().java("return Bukkit.getOnlinePlayers().size();"), 1);
            System.out.println(player.state().inventory() + " " + String.format("%d", 1));
            """;

    private final String token;
    private final Path file;
    private final AtomicBoolean isFree = new AtomicBoolean(true);

    private Runner(Path file) {
        this.file = file;
        byte[] secret = new byte[32];
        new SecureRandom().nextBytes(secret);
        token = HexFormat.of().formatHex(secret);
    }

    /**
     * Starts one for the next commands, if there are games to play in.
     */
    public static void leave() throws IOException {
        if (Games.found().isEmpty()) {
            return;
        }
        for (String name : Launcher.FOLDERS) {
            Path folder = Path.of(name).toAbsolutePath();
            if (Files.isDirectory(folder)) {
                start(folder);
                return;
            }
        }
    }

    private static void start(Path folder) throws IOException {
        String identity = Launcher.identity();
        // on Windows, nobody could replace the jar while it's in use
        Path jar = Path.of(System.getProperty("java.class.path")).toAbsolutePath();
        Path copy = folder.resolve("runner-" + Integer.toHexString(identity.hashCode()) + ".jar");
        if (!Files.exists(copy)) {
            deleteOldCopies(folder);
            Path temp = Files.createTempFile(folder, "runner", ".tmp");
            Files.copy(jar, temp, StandardCopyOption.REPLACE_EXISTING);
            move(temp, copy);
        }
        Path bin = Path.of(System.getProperty("java.home"), "bin");
        // `java` would open a window, or end with the one of the command
        Path java = Stream.of("javaw.exe", "java.exe", "java").map(bin::resolve).filter(Files::exists).findFirst().orElseThrow();
        List<String> command = new ArrayList<>(List.of(java.toString(), "-XX:TieredStopAtLevel=1", "-XX:+UseSerialGC",
                Javac.JVM_OPTION, "-cp", copy.toString(), Runner.class.getName(), folder.resolve(Launcher.FILE_NAME).toString(), identity));
        Games.found().forEach(directory -> command.add(directory.toString()));
        File output = folder.resolve("runner.log").toFile();
        ProcessBuilder builder;
        if (java.endsWith("java")) {
            // otherwise it would end with the terminal, or with Ctrl+C in it
            command.addAll(0, List.of("/bin/sh", "-c", "nohup \"$@\" > \"$0\" 2>&1 < /dev/null &", output.getPath()));
            builder = new ProcessBuilder(command);
        } else {
            builder = new ProcessBuilder(command).redirectInput(new File("NUL")).redirectErrorStream(true).redirectOutput(output);
        }
        builder.start();
    }

    private static void deleteOldCopies(Path folder) throws IOException {
        try (Stream<Path> files = Files.list(folder)) {
            for (Path old : files.filter(it -> it.getFileName().toString().matches("runner-\\w+\\.jar")).toList()) {
                try {
                    Files.delete(old);
                } catch (FileSystemException ignored) {
                    // the old runner still ends
                }
            }
        }
    }

    /**
     * @param args the file that tells the commands of it, the {@link Launcher#identity} of the jar, and the directories of
     *             the games
     */
    public static void main(String[] args) throws IOException {
        // for scenario.jar: only a command can ask the user
        System.setProperty("scenario.runner", "true");
        Stream.of(args).skip(2).map(Path::of).forEach(Games.found()::add);
        Path file = Path.of(args[0]);
        Runner runner = new Runner(file);
        try (FileChannel channel = FileChannel.open(file.resolveSibling(Launcher.FILE_NAME + ".lock"),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             FileLock ignored = lock(channel, file, args[1]);
             ServerSocket server = new ServerSocket(0, 50, InetAddress.getByAddress(new byte[]{127, 0, 0, 1}))) {
            if (ignored == null) {
                return;
            }
            watchPlugins();
            warmUp();
            // however it ends, unless it's killed
            Runtime.getRuntime().addShutdownHook(new Thread(runner::deleteFile));
            runner.write(server.getLocalPort(), args[1]);
            runner.serve(server);
        }
        System.exit(0);
    }

    /**
     * Only one is left in a folder.
     *
     * @return null if there already is one, which may still be starting
     */
    private static FileLock lock(FileChannel channel, Path file, String identity) throws IOException {
        FileLock lock = channel.tryLock();
        if (lock != null || !Files.exists(file) || Files.readString(file).contains(identity)) {
            return lock;
        }
        // of an older SDK, which ends as soon as it sees that it isn't there anymore
        Files.deleteIfExists(file);
        return channel.lock();
    }

    /**
     * For scenario.jar, which starts the server by itself.
     */
    private static void watchPlugins() {
        try {
            Class.forName("io.typst.scenario.standalone.MainKt").getMethod("watch").invoke(null);
        } catch (ClassNotFoundException e) {
            // it's sdk.jar, and the user starts the server
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void warmUp() {
        for (int i = 0; i < WARM_UPS; i++) {
            try {
                ScenarioCode code = new ScenarioCode("Scenario.java", TYPICAL_SCENARIO);
                code.compile();
                code.leavesNothing();
            } catch (ScenarioCode.CompileException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private void write(int port, String identity) throws IOException {
        Path temp = Files.createTempFile(file.getParent(), Launcher.FILE_NAME, ".tmp");
        if (temp.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            Files.setPosixFilePermissions(temp, PosixFilePermissions.fromString("rw-------"));
        }
        Files.writeString(temp, port + "\n" + token + "\n" + identity + "\n");
        move(temp, file);
    }

    private static void move(Path from, Path to) throws IOException {
        try {
            Files.move(from, to, StandardCopyOption.ATOMIC_MOVE);
        } catch (FileSystemException e) {
            // it isn't supported, or Windows refuses it while the old file is being read
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /**
     * Until no game runs anymore, or another one has taken its place.
     */
    private void serve(ServerSocket server) throws IOException {
        server.setSoTimeout(LOOK_MS);
        // once it isn't free, no command can begin anymore
        while (isNeeded() || !isFree.compareAndSet(true, false)) {
            try {
                Socket socket = server.accept();
                Thread.ofPlatform().daemon().name("runner").start(() -> answer(socket));
            } catch (SocketTimeoutException e) {
                // it looks whether it's still needed
            }
        }
    }

    private void deleteFile() {
        try {
            if (isOwner()) {
                Files.deleteIfExists(file);
            }
        } catch (IOException ignored) {
            // the commands notice that nobody answers
        }
    }

    private boolean isNeeded() {
        return isOwner() && Games.found().stream().anyMatch(directory -> new Game("game", directory).isRunning());
    }

    private boolean isOwner() {
        try {
            return Files.readString(file).contains(token);
        } catch (IOException e) {
            return false;
        }
    }

    private void answer(Socket socket) {
        try (socket) {
            socket.setTcpNoDelay(true);
            socket.setSoTimeout(REQUEST_TIMEOUT_MS);
            DataInputStream in = new DataInputStream(socket.getInputStream());
            if (!MessageDigest.isEqual(token.getBytes(), in.readUTF().getBytes())) {
                return;
            }
            String[] args = new String[in.readInt()];
            for (int i = 0; i < args.length; i++) {
                args[i] = in.readUTF();
            }
            Properties properties = new Properties();
            for (int left = in.readInt(); left > 0; left--) {
                properties.setProperty(in.readUTF(), in.readUTF());
            }
            byte[] input = in.readNBytes(in.readInt());
            socket.setSoTimeout(0);
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
            if (!isFree.compareAndSet(true, false)) {
                // it would tell that another scenario plays
                out.writeByte(Launcher.DECLINED);
                out.flush();
                return;
            }
            AtomicBoolean isDone = new AtomicBoolean();
            endWithCommand(in, isDone);
            try {
                int exitCode = run(args, properties, input, out);
                // before the command knows it, which ends then
                isDone.set(true);
                end(exitCode, out);
            } finally {
                isDone.set(true);
                isFree.set(true);
            }
        } catch (IOException e) {
            // the command was ended
        }
    }

    /**
     * Someone who ends the command, e.g. with Ctrl+C, wants the scenario to end. Only the end of the process ends its thread.
     */
    private static void endWithCommand(InputStream in, AtomicBoolean isDone) {
        Thread.ofPlatform().daemon().name("runner-watch").start(() -> {
            try {
                in.read();
            } catch (IOException ignored) {
                // it was ended
            }
            if (!isDone.get()) {
                System.exit(1);
            }
        });
    }

    private static int run(String[] args, Properties properties, byte[] input, DataOutputStream out) throws IOException {
        Properties before = (Properties) System.getProperties().clone();
        InputStream inBefore = System.in;
        PrintStream outBefore = System.out;
        PrintStream errBefore = System.err;
        int exitCode;
        try (PrintStream scenarioOut = new PrintStream(new Part(out, Launcher.OUT), true, charset(properties, "stdout.encoding"));
             PrintStream scenarioErr = new PrintStream(new Part(out, Launcher.ERR), true, charset(properties, "stderr.encoding"))) {
            properties.stringPropertyNames().forEach(name -> System.setProperty(name, properties.getProperty(name)));
            System.setIn(new ByteArrayInputStream(input));
            System.setOut(scenarioOut);
            System.setErr(scenarioErr);
            exitCode = Main.canShareProcess(args) ? runAccepted(args, out) : Launcher.DECLINED_CODE;
        } finally {
            System.setIn(inBefore);
            System.setOut(outBefore);
            System.setErr(errBefore);
            System.setProperties(before);
        }
        return exitCode;
    }

    private void end(int exitCode, DataOutputStream out) throws IOException {
        synchronized (out) {
            if (exitCode == Launcher.DECLINED_CODE) {
                out.writeByte(Launcher.DECLINED);
            } else {
                out.writeByte(Launcher.EXIT);
                out.writeInt(exitCode);
            }
            out.flush();
        }
        if (Main.hasLeftThread() || !isNeeded()) {
            // the next scenario must not find anything of this one
            deleteFile();
            Runtime.getRuntime().halt(0);
        }
    }

    private static int runAccepted(String[] args, DataOutputStream out) throws IOException {
        synchronized (out) {
            out.writeByte(Launcher.ACCEPTED);
            out.flush();
        }
        try {
            return Launcher.run(args);
        } catch (Throwable e) {
            System.out.println("ERROR  The SDK has a bug: " + e);
            e.printStackTrace(System.out);
            return Main.Verdict.ERROR.exitCode;
        }
    }

    private static Charset charset(Properties properties, String name) {
        String charset = (String) properties.remove(name);
        return charset == null ? Charset.defaultCharset() : Charset.forName(charset);
    }

    /**
     * Sends what is printed, with where it was printed to.
     */
    private static final class Part extends OutputStream {
        private final DataOutputStream out;
        private final int kind;

        Part(DataOutputStream out, int kind) {
            this.out = out;
            this.kind = kind;
        }

        @Override
        public void write(int value) throws IOException {
            write(new byte[]{(byte) value}, 0, 1);
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
            synchronized (out) {
                out.writeByte(kind);
                out.writeInt(length);
                out.write(bytes, offset, length);
            }
        }

        @Override
        public void flush() throws IOException {
            synchronized (out) {
                out.flush();
            }
        }
    }
}
