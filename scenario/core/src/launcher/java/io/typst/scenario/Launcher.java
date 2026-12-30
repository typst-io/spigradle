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
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.reflect.InvocationTargetException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;

/**
 * The command. It gives its work to the {@code Runner} that an earlier command has left, which has the compiler ready, or
 * does it by itself if there is none.
 *
 * <p>Almost all the time of a short scenario is the one to start Java, so this class loads as few others as it can: no
 * lambdas, no {@code java.nio}. An older Java has to be able to run it, to tell that a newer one is needed.
 */
public final class Launcher {
    /**
     * The folders that a runner may be in, for {@code scenario.jar} and for {@code sdk.jar}. It's only left in one that is
     * already there.
     */
    static final String[] FOLDERS = {".scenario", ".gradle/scenario"};
    static final String FILE_NAME = "runner";

    // what the runner answers with
    static final int OUT = 1;
    static final int ERR = 2;
    static final int EXIT = 3;
    /**
     * It has done nothing, since the command needs a process of its own.
     */
    static final int DECLINED = 4;
    /**
     * It begins, so nobody else may do it too.
     */
    static final int ACCEPTED = 5;

    private static final int CONNECT_TIMEOUT_MS = 300;

    // the ones that every Java sets by itself
    private static final String[] PROPERTIES_OF_JAVA = {"java.", "sun.", "jdk.", "os.", "user.", "file.", "line.", "path.",
            "native.", "stdin.", "stdout.", "stderr."};

    private Launcher() {
    }

    public static void main(String[] args) throws Throwable {
        int exitCode = askRunner(args);
        if (exitCode == DECLINED_CODE) {
            exitCode = run(args);
            System.out.flush();
            System.err.flush();
            leaveRunner();
        }
        // a thread of the scenario may still run
        Runtime.getRuntime().halt(exitCode);
    }

    static final int DECLINED_CODE = -1;

    /**
     * Runs the command in this process.
     *
     * @return the exit code, or {@link #DECLINED_CODE}
     */
    static int run(String[] args) throws Throwable {
        Class<?> program;
        try {
            program = Class.forName("io.typst.scenario.standalone.MainKt");
        } catch (ClassNotFoundException e) {
            program = Class.forName("io.typst.scenario.Main");
        }
        try {
            return (Integer) program.getMethod("run", String[].class).invoke(null, (Object) args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    private static void leaveRunner() {
        try {
            Class.forName("io.typst.scenario.Runner").getMethod("leave").invoke(null);
        } catch (ReflectiveOperationException | LinkageError e) {
            // the next command just takes longer, e.g. because this Java is too old
        }
    }

    /**
     * What has to be the same for the runner and for the command: the jar and Java.
     */
    static String identity() {
        return identity(new File(System.getProperty("java.class.path")));
    }

    static String identity(File jar) {
        return jar.getAbsolutePath() + "|" + jar.length() + "|" + jar.lastModified() + "|" + System.getProperty("java.home");
    }

    private static int askRunner(String[] args) throws IOException {
        for (String folder : FOLDERS) {
            File file = new File(folder, FILE_NAME);
            if (!file.isFile()) {
                continue;
            }
            int port;
            String token;
            try (BufferedReader in = new BufferedReader(new InputStreamReader(new FileInputStream(file), "UTF-8"))) {
                port = Integer.parseInt(in.readLine());
                token = in.readLine();
                if (!identity().equals(in.readLine())) {
                    continue;
                }
            } catch (IOException | NumberFormatException e) {
                continue;
            }
            Socket socket = new Socket(Proxy.NO_PROXY);
            try {
                // Windows would try it again for seconds
                socket.connect(new InetSocketAddress(InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), port), CONNECT_TIMEOUT_MS);
            } catch (IOException e) {
                // it was killed
                continue;
            }
            return ask(socket, token, args);
        }
        return DECLINED_CODE;
    }

    private static int ask(Socket socket, String token, String[] args) throws IOException {
        byte[] input = new byte[0];
        for (String arg : args) {
            if (arg.equals("-")) {
                input = System.in.readAllBytes();
                // for this process, if the runner doesn't do it
                System.setIn(new ByteArrayInputStream(input));
            }
        }
        FileOutputStream out = new FileOutputStream(FileDescriptor.out);
        FileOutputStream err = new FileOutputStream(FileDescriptor.err);
        boolean isAccepted = false;
        try (socket) {
            socket.setTcpNoDelay(true);
            DataOutputStream request = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
            request.writeUTF(token);
            request.writeInt(args.length);
            for (String arg : args) {
                request.writeUTF(arg);
            }
            List<String> properties = new ArrayList<>();
            for (String name : System.getProperties().stringPropertyNames()) {
                if (isOfUser(name) || name.equals("stdout.encoding") || name.equals("stderr.encoding")) {
                    properties.add(name);
                }
            }
            request.writeInt(properties.size());
            for (String name : properties) {
                request.writeUTF(name);
                request.writeUTF(System.getProperty(name));
            }
            request.writeInt(input.length);
            request.write(input);
            request.flush();
            DataInputStream answer = new DataInputStream(socket.getInputStream());
            byte[] buffer = new byte[8192];
            while (true) {
                int kind = answer.readByte();
                if (kind == DECLINED) {
                    return DECLINED_CODE;
                } else if (kind == ACCEPTED) {
                    isAccepted = true;
                    continue;
                }
                int length = answer.readInt();
                if (kind == EXIT) {
                    return length;
                }
                while (length > 0) {
                    int count = answer.read(buffer, 0, Math.min(length, buffer.length));
                    if (count < 0) {
                        break;
                    }
                    (kind == OUT ? out : err).write(buffer, 0, count);
                    length -= count;
                }
            }
        } catch (IOException e) {
            if (!isAccepted) {
                // it was just about to end
                return DECLINED_CODE;
            }
            System.out.println("ERROR  The process that ran the scenario has ended: " + e);
            // like the verdict of a scenario that couldn't run
            return 3;
        }
    }

    /**
     * Whether the user has set the property, not Java.
     */
    static boolean isOfUser(String property) {
        for (String prefix : PROPERTIES_OF_JAVA) {
            if (property.startsWith(prefix)) {
                return false;
            }
        }
        return true;
    }
}
