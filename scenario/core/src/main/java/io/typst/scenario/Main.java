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

import java.io.IOException;
import java.io.PrintStream;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Runs a scenario, all the scenarios in a folder, or the code from the standard input, and ends with the verdict.
 */
public final class Main {
    private static final int LIMIT_SECONDS = 60;
    private static final int MAX_MESSAGES = 10;
    private static final String USAGE = """
            Usage: java -jar sdk.jar <file.java> | <folder> | -
              -  runs the code from the standard input""";

    // for the lock and the names of the screenshots
    private static volatile String scenarioName = "scenario";

    enum Verdict {
        PASSED(0),
        /**
         * Code from the standard input has only looked at something. A file is a test, and {@link #UNSURE} without a check.
         */
        DONE(0),
        FAILED(1), UNSURE(2),
        /**
         * The scenario couldn't run.
         */
        ERROR(3);

        final int exitCode;

        Verdict(int exitCode) {
            this.exitCode = exitCode;
        }
    }

    private final ScenarioCode code;
    // null for the standard input
    private final String fileName;
    private final PrintStream out;
    private final long start = System.nanoTime();
    private ServerLog log;

    private Main(ScenarioCode code, String fileName, PrintStream out) {
        this.code = code;
        this.fileName = fileName;
        this.out = out;
    }

    static String scenarioName() {
        return scenarioName;
    }

    public static void main(String[] args) {
        PrintStream out = System.out;
        Verdict verdict;
        try {
            verdict = args.length == 1 ? run(args[0], out) : usage(out);
        } catch (Throwable e) {
            // Java would end with 1, like a failure
            out.println("ERROR  The SDK has a bug: " + e);
            e.printStackTrace(out);
            verdict = Verdict.ERROR;
        }
        out.flush();
        System.err.flush();
        // a thread of the scenario may still run
        Runtime.getRuntime().halt(verdict.exitCode);
    }

    private static Verdict usage(PrintStream out) {
        out.println(USAGE);
        return Verdict.ERROR;
    }

    static Verdict run(String target, PrintStream out) throws IOException, InterruptedException {
        if (target.equals("-")) {
            String code = new String(System.in.readAllBytes(), StandardCharsets.UTF_8);
            // the PowerShell of Windows adds it
            return new Main(new ScenarioCode("Scenario.java", code.replaceFirst("^\uFEFF", "")), null, out).run();
        }
        Path path = Path.of(target);
        if (Files.isDirectory(path)) {
            return runAll(path, out);
        }
        if (!Files.isRegularFile(path)) {
            out.println("ERROR  There is no file or folder " + path.toAbsolutePath());
            return List.of("start", "stop", "restart").contains(target) ? usage(out) : Verdict.ERROR;
        }
        String name = path.getFileName().toString();
        scenarioName = name.replaceFirst("\\.java$", "");
        return new Main(new ScenarioCode(name, Files.readString(path)), name, out).run();
    }

    /**
     * Runs each file in its own JVM, so that nothing of a scenario is left for the next one.
     */
    private static Verdict runAll(Path folder, PrintStream out) throws IOException, InterruptedException {
        List<Path> files;
        try (Stream<Path> all = Files.walk(folder)) {
            files = all.filter(file -> file.toString().endsWith(".java")).sorted().toList();
        }
        if (files.isEmpty()) {
            out.println("ERROR  There are no scenarios in " + folder.toAbsolutePath());
            return Verdict.ERROR;
        }
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.addAll(ManagementFactory.getRuntimeMXBean().getInputArguments());
        command.addAll(List.of("-cp", System.getProperty("java.class.path"), Main.class.getName()));
        Map<Verdict, List<String>> results = new TreeMap<>();
        for (Path file : files) {
            out.flush();
            List<String> child = new ArrayList<>(command);
            child.add(file.toString());
            int exitCode = new ProcessBuilder(child).inheritIO().start().waitFor();
            Verdict verdict = Stream.of(Verdict.values()).filter(it -> it.exitCode == exitCode).findFirst().orElse(Verdict.ERROR);
            results.computeIfAbsent(verdict, key -> new ArrayList<>()).add(folder.relativize(file).toString().replace('\\', '/'));
        }
        out.println();
        out.println(results.entrySet().stream().map(entry -> entry.getValue().size() + " " + entry.getKey()
                + (entry.getKey() == Verdict.PASSED ? "" : " (" + String.join(", ", entry.getValue()) + ")"))
                .collect(Collectors.joining(", ")));
        return summarize(results.keySet());
    }

    /**
     * A failure is certain, whatever the others are.
     */
    static Verdict summarize(java.util.Set<Verdict> verdicts) {
        return Stream.of(Verdict.FAILED, Verdict.ERROR, Verdict.UNSURE).filter(verdicts::contains).findFirst()
                .orElse(Verdict.PASSED);
    }

    private Verdict run() throws InterruptedException {
        Method main;
        Games games;
        try {
            // before anything happens in the games
            main = code.compile();
            games = Games.current();
        } catch (ScenarioCode.CompileException e) {
            return end(Verdict.ERROR, e.line, e.getMessage(), null);
        } catch (Games.BusyException e) {
            return end(Verdict.ERROR, 0, e.getMessage(), null);
        } catch (ScenarioException e) {
            return end(Verdict.UNSURE, 0, e.getMessage(), null);
        }
        log = new ServerLog(games.serverLog());
        // if someone ends this process, the code in the game would still run
        Thread cancel = new Thread(games::cancelCode);
        Runtime.getRuntime().addShutdownHook(cancel);
        Throwable[] thrown = new Throwable[1];
        Thread scenario = new Thread(() -> {
            try {
                ScenarioCode.run(main);
            } catch (Throwable e) {
                thrown[0] = e;
            }
        }, "scenario");
        scenario.setDaemon(true);
        scenario.start();
        scenario.join(LIMIT_SECONDS * 1000L);
        if (scenario.isAlive()) {
            int line = code.lineOf(scenario.getStackTrace());
            games.cancelCode();
            return end(Verdict.UNSURE, line, "didn't finish within " + LIMIT_SECONDS + " s", games);
        }
        // a check in another thread, or in a catch, has failed too
        AssertionError failure = thrown[0] instanceof AssertionError error ? error : Scenario.failure();
        String lost = findLostClient(games);
        if (failure != null) {
            int line = code.lineOf(failure.getStackTrace());
            return lost == null ? end(Verdict.FAILED, line, failure.getMessage(), games)
                    : end(Verdict.UNSURE, line, lost + ", and " + failure.getMessage(), games);
        }
        if (thrown[0] == null) {
            if (lost != null) {
                return end(Verdict.UNSURE, 0, lost, games);
            }
            if (Scenario.isChecked()) {
                return end(Verdict.PASSED, 0, null, games);
            }
            return fileName == null ? end(Verdict.DONE, 0, "nothing was checked", games)
                    : end(Verdict.UNSURE, 0, "nothing was checked: use check, eventually or continually", games);
        }
        int line = code.lineOf(thrown[0].getStackTrace());
        String message = thrown[0] instanceof ScenarioException ? thrown[0].getMessage() : thrown[0].toString();
        return end(Verdict.UNSURE, line, lost == null || isAboutPlayer(thrown[0]) ? message : lost + ", and " + message, games);
    }

    /**
     * Whether it already says what is wrong with the player. What the code of the server throws doesn't: without its player,
     * it's often a NullPointerException.
     */
    private static boolean isAboutPlayer(Throwable thrown) {
        return Stream.of(thrown.getStackTrace()).anyMatch(it -> it.getClassName().equals(Client.class.getName()));
    }

    /**
     * What was checked says nothing about the plugin if the player isn't there anymore.
     */
    private static String findLostClient(Games games) {
        for (Client client : games.used()) {
            try {
                client.requireOnline();
            } catch (ScenarioException e) {
                return e.getMessage();
            }
        }
        return null;
    }

    /**
     * @param line    where it has ended, or 0
     * @param message null if there is nothing to say
     * @param games   null if the scenario hasn't started
     */
    private Verdict end(Verdict verdict, int line, String message, Games games) {
        String place = fileName == null ? line > 0 ? "line " + line : ""
                : line > 0 ? fileName + ":" + line : fileName;
        List<String> parts = new ArrayList<>(List.of(verdict.name()));
        if (!place.isEmpty()) {
            parts.add(place);
        }
        parts.add(message != null ? message : "%.1f s".formatted((System.nanoTime() - start) / 1e9));
        out.println(String.join("  ", parts));
        if (games == null) {
            return verdict;
        }
        if (line > 0) {
            out.println("    " + code.line(line));
        }
        if (verdict != Verdict.PASSED) {
            describeClients(games.used());
        }
        for (List<String> exception : log.exceptions()) {
            out.println("    the server logged:");
            exception.forEach(it -> out.println("      " + it));
        }
        games.finish();
        return verdict;
    }

    private void describeClients(List<Client> clients) {
        for (Client client : clients) {
            String owner = clients.size() == 1 ? "" : " of " + client.name();
            try {
                List<String> messages = client.latestMessages();
                out.println("    messages" + owner + ":" + (messages.isEmpty() ? " none" : ""));
                if (messages.size() > MAX_MESSAGES) {
                    out.println("      (" + (messages.size() - MAX_MESSAGES) + " older ones)");
                }
                messages.subList(Math.max(0, messages.size() - MAX_MESSAGES), messages.size())
                        .forEach(it -> out.println("      " + it));
                out.println("    screen" + owner + ": " + client.describeScreen());
            } catch (ScenarioException e) {
                out.println("    " + client.name() + ": " + e.getMessage());
            }
        }
    }
}
