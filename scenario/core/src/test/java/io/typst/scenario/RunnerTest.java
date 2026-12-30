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

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs several commands, which share the process that the first one leaves.
 */
class RunnerTest {
    @TempDir
    Path project;
    private FakeGame server;
    private FakeGame alice;
    private Path file;

    private record Result(int exitCode, String output) {
    }

    @BeforeEach
    void start() throws Exception {
        server = new FakeGame(project.resolve(".gradle/spigradle-debug/paper"), null);
        alice = new FakeGame(project.resolve(".gradle/spigradle-debug/client"), "alice");
        file = Files.createDirectories(project.resolve(".gradle/scenario")).resolve("runner");
        awaitRunner();
    }

    @AfterEach
    void stop() throws Exception {
        long pid = awaitRunner();
        server.close();
        alice.close();
        // it has the folder open as long as it runs
        ProcessHandle.of(pid).ifPresent(process -> assertTrue(endsSoon(process), "the runner outlives the games"));
        assertFalse(Files.exists(file));
    }

    private static boolean endsSoon(ProcessHandle process) {
        try {
            process.onExit().get(20, TimeUnit.SECONDS);
            return true;
        } catch (Exception e) {
            process.destroyForcibly();
            return false;
        }
    }

    /**
     * Until two commands share a process: the runner takes a moment to start.
     */
    private long awaitRunner() throws Exception {
        for (int i = 0; i < 100; i++) {
            assertEquals(new Result(0, "PASSED\n"), run("check(1, 1);"));
            long pid = lastPid();
            run("check(1, 1);");
            if (pid == lastPid()) {
                return pid;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("no runner was left");
    }

    private Process launch(String target, String input) throws IOException {
        List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Dstdout.encoding=UTF-8", "-Dshop.name=상점", "-jar", System.getProperty("scenario-core.jar"), target));
        Process process = new ProcessBuilder(command).directory(project.toFile()).redirectErrorStream(true).start();
        try (var out = process.getOutputStream()) {
            out.write(input.getBytes(StandardCharsets.UTF_8));
        }
        return process;
    }

    private static Result resultOf(Process process) throws Exception {
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(process.waitFor(30, TimeUnit.SECONDS));
        return new Result(process.exitValue(), output.replace("\r\n", "\n").replaceAll("  \\d+\\.\\d s\n", "\n"));
    }

    private Result run(String code) throws Exception {
        return resultOf(launch("-", code));
    }

    /**
     * The process that the last scenario has played in.
     */
    private long lastPid() throws IOException {
        return Long.parseLong(Files.readString(server.directory.resolve("scenario.lock")).replaceAll("\\D", ""));
    }

    private long runnerPid() throws Exception {
        run("check(1, 1);");
        return lastPid();
    }

    @Test
    void scenariosShareTheProcess() throws Exception {
        long pid = runnerPid();
        Result result = run("""
                client("alice").chat("안녕");
                System.out.println(client("alice").messages() + System.getProperty("shop.name"));
                System.err.println("err");
                check(server().java("3"), 4);
                """);
        assertEquals(new Result(1, """
                [You said 안녕]상점
                err
                FAILED  line 4  expected 4, but was 3
                    check(server().java("3"), 4);
                    messages:
                      You said 안녕
                    screen: closed (every run starts with the menu closed, so open it first)
                """), result);
        // neither the failure nor the player is left
        assertEquals(new Result(0, "DONE  nothing was checked\n"), run("server();"));
        assertEquals(new Result(2, "UNSURE  line 1  oops\n    server().command(\"nope\");\n").exitCode, run("server().command(\"nope\");").exitCode);
        assertTrue(run("nope();").output.startsWith("ERROR  line 1  cannot find symbol\n"));
        assertEquals(new Result(0, "null\nPASSED\n"), run("System.out.println(System.getProperty(\"nope\")); check(true);"));
        assertEquals(pid, lastPid());
    }

    @Test
    void whatCouldLeaveSomethingGetsItsOwnProcess() throws Exception {
        long pid = runnerPid();
        // the input isn't lost, and nothing is printed twice
        assertEquals(new Result(0, "안녕\nPASSED\n"), run("new Thread(() -> {}).start(); System.out.println(\"안녕\"); check(true);"));
        assertNotEquals(pid, lastPid());
        assertEquals(new Result(7, ""), run("System.exit(7);"));
        // the runner is still there
        assertEquals(pid, runnerPid());
        Path folder = Files.createDirectory(project.resolve("scenarios"));
        Files.writeString(folder.resolve("A.java"), "check(1, 1);");
        Files.writeString(folder.resolve("B.java"), "new Thread(() -> {}).start(); System.out.println(\"안녕\"); check(1, 2);");
        Files.writeString(folder.resolve("C.java"), "server();");
        Result all = resultOf(launch("scenarios", ""));
        assertEquals(1, all.exitCode, all.output);
        assertTrue(all.output.startsWith("PASSED  A.java\n안녕\nFAILED  B.java:1  expected 2, but was 1\n"), all.output);
        assertTrue(all.output.endsWith("\n1 PASSED, 1 FAILED (B.java), 1 UNSURE (C.java)\n"), all.output);
    }

    @Test
    void aFileThatIsNotClosedIsFreeForTheNextScenario() throws Exception {
        long pid = runnerPid();
        assertEquals(new Result(0, "PASSED\n"), run("""
                var out = new java.io.FileWriter("notes.txt");
                out.write("1");
                out.flush();
                check(java.nio.file.Files.readString(java.nio.file.Path.of("notes.txt")), "1");
                """));
        // the end of the process closes it: in the runner, only the garbage collector would, at some time
        assertNotEquals(pid, lastPid());
        // Windows doesn't let anyone delete a file that is open
        assertEquals(new Result(0, "PASSED\n"), run("check(java.nio.file.Files.deleteIfExists(java.nio.file.Path.of(\"notes.txt\")));"));
        // which doesn't cost the next one the runner
        assertEquals(pid, lastPid());
    }

    @Test
    void onlyOneScenarioPlaysAtATime() throws Exception {
        Process first = launch("-", "server().java(\"hang\");");
        while (!server.calls.contains("java.execute")) {
            Thread.sleep(20);
        }
        Result second = run("check(true);");
        assertEquals(3, second.exitCode, second.output);
        assertTrue(second.output.startsWith("ERROR  Another scenario already plays there: scenario (pid "), second.output);
        // the code in the server ends too, although the command can't do anything anymore
        first.destroyForcibly().waitFor();
        assertTrue(server.cancelled.await(10, TimeUnit.SECONDS));
        // the scenario that was ended has taken the runner with it, which leaves nothing that slows the next command down
        for (int i = 0; i < 500 && Files.exists(file); i++) {
            Thread.sleep(20);
        }
        assertFalse(Files.exists(file));
    }

    @Test
    void anotherSdkIsNotRunByTheOldOne() throws Exception {
        long pid = runnerPid();
        List<String> lines = new ArrayList<>(Files.readAllLines(file));
        lines.set(2, lines.get(2).replaceFirst("\\|\\d+\\|", "|1|"));
        Files.write(file, lines);
        assertEquals(new Result(0, "PASSED\n"), run("check(1, 1);"));
        assertNotEquals(pid, lastPid());
        assertTrue(ProcessHandle.of(pid).map(RunnerTest::endsSoon).orElse(true));
    }
}
