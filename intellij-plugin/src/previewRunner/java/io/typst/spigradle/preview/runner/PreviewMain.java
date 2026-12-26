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

package io.typst.spigradle.preview.runner;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Runs a bukkit-view preview function inside the user's project classpath and streams the rendered slots to the IDE.
 *
 * <p>Protocol: every line the IDE reads from stdout that starts with {@link #PREFIX} is a JSON event. Everything else
 * the user code prints is moved to stderr. The IDE sends commands on stdin, one per line:
 * {@code click <slot> <LEFT|RIGHT|SHIFT_LEFT|SHIFT_RIGHT|MIDDLE|DROP>}, {@code close}, {@code reopen}, {@code exit},
 * and for the made-up arguments {@code set <path> <token>}, {@code reset <path>} and {@code reset}, with the path and
 * the token in Base64.
 *
 * <p>The optional {@code --arguments-file} describes the function's parameters and earlier edits, one per line with
 * Base64 fields: {@code parameter <name> <nullable> [<default value>]} and {@code set <path> <token>}.
 */
public final class PreviewMain {
    public static final String PREFIX = "@@SPIGRADLE_PREVIEW@@";
    private static final Charset UTF_8 = Charset.forName("UTF-8");

    private static PrintStream protocol;

    private PreviewMain() {
    }

    public static void main(String[] args) throws Exception {
        protocol = new PrintStream(new FileOutputStream(FileDescriptor.out), true, "UTF-8");
        PrintStream err = new PrintStream(new FileOutputStream(FileDescriptor.err), true, "UTF-8");
        System.setOut(err);

        Map<String, String> options = parse(args);
        String classpathFile = require(options, "classpath-file");
        String className = require(options, "class");
        String methodName = require(options, "method");

        List<TargetFunction.ParameterInfo> parameters = new ArrayList<TargetFunction.ParameterInfo>();
        Map<String, String> edits = new LinkedHashMap<String, String>();
        if (options.containsKey("arguments-file")) {
            for (String line : Files.readAllLines(new File(options.get("arguments-file")).toPath(), UTF_8)) {
                String[] parts = line.trim().split(" ");
                if (parts[0].equals("parameter")) {
                    parameters.add(new TargetFunction.ParameterInfo(decode(parts[1]), Boolean.parseBoolean(parts[2]),
                            parts.length > 3 ? decode(parts[3]) : null));
                } else if (parts[0].equals("set")) {
                    edits.put(decode(parts[1]), decode(parts[2]));
                }
            }
        }

        List<URL> urls = new ArrayList<URL>();
        for (String line : Files.readAllLines(new File(classpathFile).toPath(), UTF_8)) {
            String path = line.trim();
            if (!path.isEmpty()) urls.add(new File(path).toURI().toURL());
        }
        ClassLoader parent = ClassLoader.getSystemClassLoader().getParent();
        URLClassLoader loader = new URLClassLoader(urls.toArray(new URL[0]), parent);
        Thread.currentThread().setContextClassLoader(loader);

        PreviewSession session = new PreviewSession(loader, className, methodName, options.get("descriptor"), parameters, edits);
        try {
            session.boot();
            emit(session.open());
        } catch (Throwable t) {
            emit(session.failure("Could not open the view", t));
        }

        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, UTF_8));
        String line;
        while ((line = in.readLine()) != null) {
            String[] parts = line.trim().split("\\s+");
            if (parts.length == 0 || parts[0].isEmpty()) continue;
            String command = parts[0];
            if ("exit".equals(command)) break;
            try {
                if ("click".equals(command) && parts.length >= 3) {
                    emit(session.click(Integer.parseInt(parts[1]), parts[2]));
                } else if ("close".equals(command)) {
                    emit(session.closeByPlayer());
                } else if ("reopen".equals(command)) {
                    emit(session.open());
                } else if ("set".equals(command) && parts.length >= 3) {
                    emit(session.set(decode(parts[1]), decode(parts[2])));
                } else if ("reset".equals(command)) {
                    emit(session.reset(parts.length >= 2 ? decode(parts[1]) : null));
                } else {
                    emit(PreviewSession.error("Unknown command: " + line, null));
                }
            } catch (Throwable t) {
                String failed = t instanceof ValueFactory.InvalidEdit ? "Value not changed"
                        : session.isOpen() ? "The view action failed" : "Could not open the view";
                emit(session.failure(failed, t));
            }
        }
        session.shutdown();
        System.exit(0);
    }

    private static String decode(String field) {
        return new String(Base64.getDecoder().decode(field), UTF_8);
    }

    static void emit(Map<String, Object> event) {
        synchronized (PreviewMain.class) {
            protocol.println(PREFIX + Json.write(event));
            protocol.flush();
        }
    }

    private static Map<String, String> parse(String[] args) {
        Map<String, String> options = new LinkedHashMap<String, String>();
        for (int i = 0; i + 1 < args.length; i += 2) {
            if (!args[i].startsWith("--")) throw new IllegalArgumentException("Unexpected argument " + args[i]);
            options.put(args[i].substring(2), args[i + 1]);
        }
        return options;
    }

    private static String require(Map<String, String> options, String key) {
        String value = options.get(key);
        if (value == null) throw new IllegalArgumentException("Missing --" + key);
        return value;
    }
}
