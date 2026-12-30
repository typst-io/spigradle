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

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.PrintStream;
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
    private static volatile boolean hasLeftThread;
    // was compiled to look at it, and is likely to run next
    private static ScenarioCode compiled;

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

    /**
     * For a process that only runs one scenario. The command is {@link Launcher}.
     */
    public static void main(String[] args) {
        int exitCode = run(args);
        System.out.flush();
        System.err.flush();
        // a thread of the scenario may still run
        Runtime.getRuntime().halt(exitCode);
    }

    /**
     * @return the exit code
     */
    public static int run(String[] args) {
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
        return verdict.exitCode;
    }

    private static Verdict usage(PrintStream out) {
        out.println(USAGE);
        return Verdict.ERROR;
    }

    private static Verdict run(String target, PrintStream out) throws IOException, InterruptedException {
        Path path = Path.of(target);
        if (!target.equals("-") && Files.isDirectory(path)) {
            return runAll(path, out);
        }
        if (!target.equals("-") && !Files.isRegularFile(path)) {
            out.println("ERROR  There is no file or folder " + path.toAbsolutePath());
            return List.of("start", "stop", "restart").contains(target) ? usage(out) : Verdict.ERROR;
        }
        return runOnce(read(target), target, out);
    }

    /**
     * @param target the file, or {@code -} for the standard input
     */
    private static ScenarioCode read(String target) throws IOException {
        ScenarioCode code;
        if (target.equals("-")) {
            byte[] input = System.in.readAllBytes();
            // to be read again
            System.setIn(new ByteArrayInputStream(input));
            // the PowerShell of Windows adds it
            code = new ScenarioCode("Scenario.java", new String(input, StandardCharsets.UTF_8).replaceFirst("^\uFEFF", ""));
        } else {
            Path path = Path.of(target);
            code = new ScenarioCode(path.getFileName().toString(), Files.readString(path));
        }
        ScenarioCode last = compiled;
        // only once, since its classes have the static fields of the last run
        compiled = null;
        return last != null && last.isSame(code) ? last : code;
    }

    private static Verdict runOnce(ScenarioCode code, String target, PrintStream out) throws InterruptedException {
        String fileName = target.equals("-") ? null : Path.of(target).getFileName().toString();
        scenarioName = fileName == null ? "scenario" : fileName.replaceFirst("\\.java$", "");
        try {
            return new Main(code, fileName, out).run();
        } finally {
            Games.leave();
            Scenario.reset();
        }
    }

    /**
     * Whether the command can run in a process that runs others too. Nothing happens yet.
     */
    static boolean canShareProcess(String[] args) throws IOException {
        for (String arg : args) {
            // each scenario of a folder is looked at by itself
            if (arg.equals("-") || arg.endsWith(".java") && Files.isRegularFile(Path.of(arg))) {
                ScenarioCode code = read(arg);
                boolean canShare = canShareProcess(code);
                compiled = code;
                return canShare;
            }
        }
        return true;
    }

    private static boolean canShareProcess(ScenarioCode code) {
        try {
            code.compile();
            return code.leavesNothing();
        } catch (ScenarioCode.CompileException e) {
            // it doesn't run at all
            return true;
        }
    }

    /**
     * Whether a scenario that took too long still runs in this process.
     */
    static boolean hasLeftThread() {
        return hasLeftThread;
    }

    /**
     * Runs the files one after the other. Nothing of a scenario may be left for the next one, so each gets its own JVM if it
     * could leave something.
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
        Map<Verdict, List<String>> results = new TreeMap<>();
        for (Path file : files) {
            ScenarioCode code = read(file.toString());
            Verdict verdict = !hasLeftThread && canShareProcess(code) ? runOnce(code, file.toString(), out) : runAlone(file, out);
            results.computeIfAbsent(verdict, key -> new ArrayList<>()).add(folder.relativize(file).toString().replace('\\', '/'));
        }
        out.println();
        out.println(results.entrySet().stream().map(entry -> entry.getValue().size() + " " + entry.getKey()
                + (entry.getKey() == Verdict.PASSED ? "" : " (" + String.join(", ", entry.getValue()) + ")"))
                .collect(Collectors.joining(", ")));
        return summarize(results.keySet());
    }

    private static Verdict runAlone(Path file, PrintStream out) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.addAll(List.of("-XX:TieredStopAtLevel=1", "-XX:+UseSerialGC", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8"));
        System.getProperties().stringPropertyNames().stream().filter(Launcher::isOfUser)
                .forEach(name -> command.add("-D" + name + "=" + System.getProperty(name)));
        command.addAll(List.of("-cp", System.getProperty("java.class.path"), Main.class.getName(), file.toString()));
        // what this process prints may go elsewhere than to its own output
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        process.getOutputStream().close();
        try (BufferedReader output = process.inputReader(StandardCharsets.UTF_8)) {
            output.lines().forEach(out::println);
        }
        int exitCode = process.waitFor();
        return Stream.of(Verdict.values()).filter(it -> it.exitCode == exitCode).findFirst().orElse(Verdict.ERROR);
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
        try {
            return play(main, games);
        } finally {
            Runtime.getRuntime().removeShutdownHook(cancel);
        }
    }

    private Verdict play(Method main, Games games) throws InterruptedException {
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
            hasLeftThread = true;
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
