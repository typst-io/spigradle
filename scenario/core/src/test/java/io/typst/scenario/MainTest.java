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

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs {@code sdk.jar} like an AI does, with fake games.
 */
class MainTest {
    @TempDir
    Path project;
    private FakeGame server;
    private FakeGame alice;

    private record Result(int exitCode, String output) {
    }

    @BeforeEach
    void start() throws IOException {
        Files.createDirectory(project.resolve("temp"));
        server = new FakeGame(project.resolve(".gradle/spigradle-debug/paper"), null);
        alice = new FakeGame(project.resolve(".gradle/spigradle-debug/client"), "alice");
    }

    @AfterEach
    void stop() {
        server.close();
        alice.close();
    }

    private Process launch(String target, String input) throws IOException {
        Process process = new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-XX:TieredStopAtLevel=1",
                "-Dstdout.encoding=UTF-8", "-Djava.io.tmpdir=" + project.resolve("temp"),
                "-jar", System.getProperty("scenario-core.jar"), target
        ).directory(project.toFile()).redirectErrorStream(true).start();
        try (var out = process.getOutputStream()) {
            out.write(input.getBytes(StandardCharsets.UTF_8));
        }
        return process;
    }

    private Result run(String target, String input) throws Exception {
        Process process = launch(target, input);
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        assertTrue(process.waitFor(30, TimeUnit.SECONDS));
        return new Result(process.exitValue(), output);
    }

    private void write(String name, String code) throws IOException {
        Path file = project.resolve("scenarios").resolve(name);
        Files.createDirectories(file.getParent());
        Files.writeString(file, code);
    }

    @Test
    void passed() throws Exception {
        write("Shop.java", """
                import static io.typst.scenario.Scenario.*;
                import io.typst.scenario.*;

                void main() {
                    Client alice = client("alice");
                    check(alice.messages().size(), 0);
                    alice.chat("/shop 안녕");
                    eventually(() -> alice.messages().contains("said /shop 안녕"), true);
                    alice.clearMessages();
                    check(alice.messages().isEmpty());
                    check(server().command("list"), "ran list\\nsecond line");
                    check(server().java("3"), 3);
                    check(alice.java("null"), null);
                    delay(ticks(2));
                    System.out.println("shot " + alice.screenshot());
                }
                """);
        Result result = run("scenarios/Shop.java", "");
        assertEquals(0, result.exitCode, result.output);
        Path screenshot = Path.of(result.output.lines().filter(line -> line.startsWith("shot ")).findFirst().orElseThrow()
                .substring("shot ".length()));
        assertEquals(project.resolve("temp"), screenshot.getParent());
        assertTrue(screenshot.getFileName().toString().matches("Shop-alice-1-\\d+\\.png"), result.output);
        assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(screenshot));
        assertTrue(result.output.lines().toList().getLast().matches("PASSED  Shop\\.java  \\d+\\.\\d s"), result.output);
        // the menu of the last scenario is closed first
        assertTrue(alice.calls.indexOf("reset") < alice.calls.indexOf("chat.send"));
        assertTrue(server.calls.contains("ticks.wait"));
        assertTrue(alice.syncedWithPlugin);
    }

    @Test
    void thePlayerActs() throws Exception {
        Result result = run("-", """
                var alice = client("alice");
                alice.hover(13);
                alice.press("shift", "left_click");
                alice.hover(OUTSIDE);
                alice.hover("Accept");
                alice.input("[Shop]\\n64");
                alice.hold("sneak", "forward");
                alice.release("forward");
                alice.lookAt(1.5, 64, 2);
                check(alice.complete("/ferry "), List.of("refund"));
                """);
        assertEquals(0, result.exitCode, result.output);
        // the messages before the scenario aren't clicked
        String actions = String.join("\n", alice.actions).replaceFirst("\"since\":\\d{10,}", "\"since\":1");
        // what is still held is let go of at the end
        assertEquals("""
                mouse.hover {"slot":13}
                keys {"keys":["shift","left_click"],"mode":"press"}
                mouse.hover {"slot":-999}
                mouse.hover {"text":"Accept","since":1}
                screen.input {"text":"[Shop]\\n64"}
                keys {"keys":["sneak","forward"],"mode":"hold"}
                keys {"keys":["forward"],"mode":"release"}
                look {"x":1.5,"y":64.0,"z":2.0}
                keys {"keys":[],"mode":"release"}""", actions);
    }

    @Test
    void whatTheLastScenarioHasLeftIsIgnored() throws Exception {
        Result result = run("-", """
                var alice = client("alice");
                alice.hover("Accept");
                alice.chat("/shop");
                alice.clearMessages();
                alice.hover("Accept");
                check(server().command("list").contains("ran"));
                """);
        assertEquals(0, result.exitCode, result.output);
        List<Long> since = alice.actions.stream().filter(action -> action.startsWith("mouse.hover"))
                .map(action -> Long.parseLong(action.replaceFirst(".*\"since\":(\\d+).*", "$1"))).toList();
        assertEquals(2, since.size());
        assertTrue(since.get(0) < since.get(1), "messages before clearMessages() aren't clicked: " + since);
        // a killed scenario may have left them on
        assertEquals("packets.unwatch", alice.calls.getFirst());
        assertTrue(server.calls.indexOf("events.unwatch") < server.calls.indexOf("command.run"), server.calls.toString());
    }

    @Test
    void aGameElsewhereIsNotCalled() throws Exception {
        Path file = server.directory.resolve("scenario.json");
        Files.writeString(file, Files.readString(file).replace("127.0.0.1", "192.0.2.1"));
        Result result = run("-", "server().command(\"list\");");
        assertEquals(2, result.exitCode, result.output);
        assertTrue(result.output.contains("The server isn't on this computer"), result.output);
    }

    @Test
    void whatThePlayerSees() throws Exception {
        Result result = run("-", """
                var alice = client("alice");
                var screen = alice.screen();
                check(screen.slot(13).name(), "Stone");
                check(screen.slot(13).lore(), List.of("Old"));
                check(screen.slot(0), null);
                check(screen.widgets().get(1).value(), "Bob");
                check(screen.carried().id(), "minecraft:dirt");
                var state = alice.state();
                check(state.selectedSlot(), 3);
                check(state.inventory().getFirst().inventory());
                check(state.target().block(), "minecraft:dirt");
                check(state.sidebar().lines(), List.of("alice 3"));
                check(state.bossBars().getFirst().progress(), 0.5);
                check(state.tabHeader(), null);
                System.out.println(screen);
                System.out.println(state.inventory() + " " + state.target());
                """);
        assertEquals(0, result.exitCode, result.output);
        assertTrue(result.output.startsWith("""
                ContainerScreen "Shop", slots [13: stone x5 "Stone" [Old], own 36: stick], \
                widgets [button "Buy" (inactive), text_field "Name" = "Bob"], carried dirt
                [0: stone x64] minecraft:dirt at 0.0, 63.0, 2.0, north
                """), result.output);
    }

    @Test
    void recordsEventsAndPackets() throws Exception {
        Result result = run("-", """
                var alice = client("alice");
                var events = server().watch("BlockBreakEvent");
                check(events.size(), 1);
                check(events.get(0).cancelledBy(), List.of("Lands"));
                var packets = alice.watch("ClientboundSoundPacket");
                check(packets.getFirst().values().get("getX"), 3);
                alice.unwatch("ClientboundSoundPacket");
                server().unwatch("BlockBreakEvent");
                server().watch("ServerTickStartEvent").size();
                """);
        assertEquals(2, result.exitCode, result.output);
        assertTrue(result.output.contains("More than 1000 events of the type ServerTickStartEvent came"), result.output);
        // nothing is recorded after the scenario
        assertEquals("events.unwatch", server.calls.getLast());
        assertEquals("packets.unwatch", alice.calls.getLast());
    }

    @Test
    void theClientIsReadAfterWhatTheServerHasSent() throws Exception {
        assertEquals(0, run("-", """
                var alice = client("alice");
                alice.chat("a");
                alice.java("b");
                server().command("c");
                alice.messages();
                check(true);
                """).exitCode);
        List<String> calls = alice.calls.stream().filter(it -> List.of("sync", "chat.send", "java.execute", "chat.read").contains(it)).toList();
        // not twice between two actions, and again after the server did something
        assertEquals(List.of("chat.send", "sync", "java.execute", "sync", "sync", "chat.read"), calls);
    }

    @Test
    void keysAndViewsAreOnlyWaitedForByWhatLooksAtThem() throws Exception {
        assertEquals(0, run("-", """
                var alice = client("alice");
                alice.state();
                alice.hold("sneak");
                alice.lookAt(1.5, 64, 2);
                alice.release("sneak");
                delay(ticks(1));
                server().java("3");
                alice.state();
                check(true);
                """).exitCode);
        List<String> calls = alice.calls.stream().filter(it -> List.of("sync", "keys", "look", "player.state").contains(it)).toList();
        // three in a row, then once for the server, and once for what it did. The keys are let go of at the end
        assertEquals(List.of("sync", "player.state", "keys", "look", "keys", "sync", "sync", "player.state", "keys"), calls);
    }

    @Test
    void whatGoesAnotherWayThanTheKeysWaitsForThem() throws Exception {
        assertEquals(0, run("-", """
                var alice = client("alice");
                alice.state();
                alice.hold("sneak");
                alice.chat("the chat has its own thread");
                alice.release("sneak");
                alice.hold("use");
                alice.hold("forward");
                check(true);
                """).exitCode);
        List<String> calls = alice.calls.stream().filter(it -> List.of("sync", "keys", "chat.send").contains(it)).toList();
        // the last sync is for a menu that the click may have opened, and the last keys are let go of at the end
        assertEquals(List.of("sync", "keys", "sync", "chat.send", "sync", "keys", "keys", "sync", "keys", "keys"), calls);
    }

    @Test
    void theServerGoesOnAfterAPlayerWhoIsGone() throws Exception {
        Result result = run("-", """
                var alice = client("alice");
                alice.state();
                alice.hold("sneak");
                server().command("before");
                alice.chat("/leave");
                check(server().command("list").contains("ran"));
                """);
        assertEquals(2, result.exitCode, result.output);
        assertTrue(result.output.contains("alice was disconnected"), result.output);
        assertTrue(server.calls.stream().filter("command.run"::equals).count() == 2, server.calls.toString());
    }

    @Test
    void failed() throws Exception {
        Result result = run("-", """
                var alice = client("alice");
                alice.chat("hi");
                eventually(seconds(0.1), () -> server().java("3"), 0);
                alice.chat("never");
                """);
        assertEquals(1, result.exitCode, result.output);
        assertEquals("""
                FAILED  line 3  expected 0, but was 3 after 0.1 s
                    eventually(seconds(0.1), () -> server().java("3"), 0);
                    messages:
                      You said hi
                    screen: closed (every run starts with the menu closed, so open it first)
                """, result.output);
    }

    @Test
    void aMenuThatWasOpenIsJustClosed() throws Exception {
        for (String use : List.of("screen()", "hover(13)")) {
            Result result = run("-", "client(\"alice\")." + use + ";\ncheck(1, 2);");
            assertEquals(1, result.exitCode, result.output);
            assertTrue(result.output.endsWith("    screen: closed\n"), result.output);
        }
    }

    @Test
    void onlyAFileHasToCheckSomething() throws Exception {
        assertEquals(new Result(0, "DONE  nothing was checked\n"), run("-", "server();"));
        // the player and what is open are still shown
        Result client = run("-", "client(\"alice\").chat(\"hi\");");
        assertEquals(new Result(0, """
                DONE  nothing was checked
                    messages:
                      You said hi
                    screen: closed (every run starts with the menu closed, so open it first)
                """), client);
        write("Look.java", "server();");
        assertEquals(new Result(2, "UNSURE  Look.java  nothing was checked: use check, eventually or continually\n"),
                run("scenarios/Look.java", ""));
    }

    @Test
    void codeWithoutACheckIsUnsureIfItBreaks() throws Exception {
        Result lost = run("-", "client(\"alice\").chat(\"/leave\");");
        assertEquals(2, lost.exitCode, lost.output);
        assertTrue(lost.output.startsWith("UNSURE  alice was disconnected: Kicked for spamming\n"), lost.output);
        assertEquals(2, run("-", "server().java(\"error\");").exitCode);
    }

    @Test
    void unsure() throws Exception {
        assertEquals(new Result(2, "UNSURE  line 1  No client is named \"bob\". Running: alice\n    check(client(\"bob\").messages().isEmpty());\n"),
                run("-", "check(client(\"bob\").messages().isEmpty());"));
        Result error = run("-", "check(true);\nserver().java(\"error\");");
        assertEquals(new Result(2, """
                UNSURE  line 2  java.lang.NullPointerException
                  at line 1 of the code
                    server().java("error");
                """), error);
    }

    @Test
    void aLostPlayerIsNoFailure() throws Exception {
        Result result = run("-", """
                var alice = client("alice");
                alice.chat("/leave");
                check(server().java("3"), 0);
                """);
        assertEquals(2, result.exitCode, result.output);
        assertTrue(result.output.startsWith("UNSURE  line 3  alice was disconnected: Kicked for spamming, and expected 0, but was 3\n"), result.output);
        assertTrue(result.output.contains("      You said /leave\n"), result.output);
    }

    @Test
    void aLostPlayerIsNoSuccess() throws Exception {
        Result result = run("-", """
                client("alice").chat("/leave");
                check(server().java("3"), 3);
                """);
        assertEquals(2, result.exitCode, result.output);
        assertTrue(result.output.startsWith("UNSURE  alice was disconnected: Kicked for spamming\n"), result.output);
    }

    @Test
    void aFailureIsNotLost() throws Exception {
        Result thread = run("-", """
                Thread bob = new Thread(() -> check(1, 2));
                bob.start();
                bob.join();
                """);
        assertEquals(1, thread.exitCode, thread.output);
        assertTrue(thread.output.contains("FAILED  line 1  expected 2, but was 1\n"), thread.output);
        Result caught = run("-", """
                try {
                    check(1, 2);
                } catch (Throwable e) {
                    throw new IllegalStateException(e);
                }
                """);
        assertEquals(1, caught.exitCode, caught.output);
        assertTrue(caught.output.startsWith("FAILED  line 2  expected 2, but was 1\n"), caught.output);
    }

    @Test
    void aCommandThatDoesNotRunIsAnError() throws Exception {
        Result result = run("-", "check(true);\nserver().command(\"nope\");");
        assertEquals(2, result.exitCode, result.output);
        assertTrue(result.output.startsWith("UNSURE  line 2  The command didn't run: nope\nran nope\n"), result.output);
    }

    @Test
    void manyTitles() throws Exception {
        Result result = run("-", "server().java(\"titles\"); client(\"alice\").java(\"titles\"); check(!client(\"alice\").messages().contains(\"title 1\"));");
        assertEquals(2, result.exitCode, result.output);
        assertTrue(result.output.contains("alice got more than 2000 messages, so the first ones are lost"), result.output);
    }

    @Test
    void manyMessages() throws Exception {
        Result lost = run("-", """
                var alice = client("alice");
                alice.java("spam");
                check(alice.messages().contains("error"), false);
                """);
        assertEquals(2, lost.exitCode, lost.output);
        assertTrue(lost.output.startsWith("UNSURE  line 3  alice got more than 2000 messages"), lost.output);
        // what is remembered is still shown
        Result failed = run("-", """
                var alice = client("alice");
                alice.java("spam");
                alice.clearMessages();
                check(1, 2);
                """);
        assertEquals(1, failed.exitCode, failed.output);
        assertTrue(failed.output.contains("      (1990 older ones)\n      spam 2490\n"), failed.output);
        assertTrue(failed.output.endsWith("    screen: closed (every run starts with the menu closed, so open it first)\n"), failed.output);
    }

    @Test
    void functionsOfALostPlayerThrow() throws Exception {
        Result result = run("-", """
                var alice = client("alice");
                check(true);
                alice.chat("/leave");
                alice.chat("again");
                """);
        assertEquals(2, result.exitCode, result.output);
        assertTrue(result.output.startsWith("UNSURE  line 4  alice was disconnected: Kicked for spamming\n    alice.chat(\"again\");\n"), result.output);
    }

    @Test
    void aPlayerWhomTheLastScenarioHasLeftDeadIsAlive() throws Exception {
        alice.isDead = true;
        Result result = run("-", """
                var alice = client("alice");
                alice.chat("hi");
                // what came of the respawn doesn't belong to this scenario
                check(alice.messages(), List.of("You said hi"));
                // nor does the loading screen
                check(alice.screen().type(), "ContainerScreen");
                """);
        assertEquals(0, result.exitCode, result.output);
        // only then: a scenario doesn't wait for nothing
        assertEquals("sync", alice.calls.get(alice.calls.indexOf("reset") + 1));
        int before = alice.calls.size();
        assertEquals(0, run("-", "client(\"alice\").chat(\"hi\"); check(true);").exitCode);
        List<String> calls = alice.calls.subList(before, alice.calls.size());
        assertEquals("status", calls.get(calls.indexOf("reset") + 1));
    }

    @Test
    void theScreenWorksBeforeThePlayerHasJoined() throws Exception {
        alice.isAsking = true;
        Result result = run("-", """
                var alice = client("alice");
                check(alice.screen().type(), "PackConfirmScreen");
                alice.screenshot();
                alice.hover("Proceed");
                alice.press("left_click");
                eventually(() -> !alice.screen().isOpen());
                alice.chat("hi");
                check(alice.messages().contains("You said hi"));
                """);
        assertEquals(0, result.exitCode, result.output);
        // it would close the question without an answer
        assertFalse(alice.calls.contains("reset"));
    }

    @Test
    void whatNeedsTheServerFailsBeforeThePlayerHasJoined() throws Exception {
        for (String use : List.of("chat(\"hi\")", "messages()", "clearMessages()", "state()", "complete(\"/\")", "lookAt(1, 2, 3)",
                "java(\"3\")", "watch(\"ClientboundSoundPacket\")", "unwatch(\"ClientboundSoundPacket\")")) {
            alice.isAsking = true;
            alice.actions.clear();
            Result result = run("-", "check(true);\nclient(\"alice\")." + use + ";");
            assertEquals(2, result.exitCode, use + result.output);
            assertEquals("UNSURE  line 2  alice isn't on the server: PackConfirmScreen \"Resource pack\" is open, with the buttons "
                    + "[Proceed, Disconnect]. Before the player has "
                    + "joined, only screen(), screenshot(), hover(\"text\"), press and input work. Click what the screen asks for, and "
                    + "wait with eventually(seconds(30), () -> !client(\"alice\").screen().isOpen())", result.output.lines().findFirst().orElseThrow());
            assertEquals(List.of(), alice.actions, use);
        }
    }

    @Test
    void errorsOfTheScreenAreShownBeforeThePlayerHasJoined() throws Exception {
        alice.isAsking = true;
        Result result = run("-", "client(\"alice\").hover(\"Nope\");");
        assertTrue(result.output.startsWith("UNSURE  line 1  PackConfirmScreen has no button or text field 'Nope', there are: [Proceed]\n"),
                result.output);
    }

    @Test
    void theScreenOfALostPlayerThrows() throws Exception {
        alice.disconnected = "You are banned";
        for (String use : List.of("screen()", "screenshot()", "hover(\"Proceed\")", "press(\"left_click\")", "input(\"a\")")) {
            Result result = run("-", "client(\"alice\")." + use + ";");
            assertTrue(result.output.startsWith("UNSURE  line 1  alice was disconnected: You are banned\n"), use + result.output);
        }
        assertEquals(List.of(), alice.actions);
    }

    @Test
    void aWaitEndsAsSoonAsThePlayerIsLost() throws Exception {
        for (String wait : List.of("delay(seconds(25));", "delay(ticks(500));", "eventually(seconds(25), () -> server().java(\"3\"), 4);",
                "continually(ticks(500), () -> server().java(\"3\"), 3);")) {
            alice.disconnected = null;
            alice.calls.clear();
            Process process = launch("-", "client(\"alice\").chat(\"hi\");\n" + wait);
            // it's kicked while the scenario waits
            for (int i = 0; i < 500 && !alice.calls.contains("chat.send"); i++) {
                Thread.sleep(10);
            }
            Thread.sleep(500);
            assertTrue(process.isAlive(), wait);
            long kickedAt = System.nanoTime();
            alice.disconnected = "You are banned";
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
            assertTrue(System.nanoTime() - kickedAt < TimeUnit.SECONDS.toNanos(5), wait);
            assertTrue(output.startsWith("UNSURE  line 2  alice was disconnected: You are banned\n    " + wait + "\n"), wait + output);
        }
    }

    @Test
    void theServerCanBeSeenAfterThePlayerIsLost() throws Exception {
        Result result = run("-", """
                client("alice").chat("/leave");
                System.out.println("banned: " + server().java("3"));
                eventually(() -> server().java("3"), 3);
                """);
        assertEquals(2, result.exitCode, result.output);
        assertTrue(result.output.startsWith("banned: 3\nUNSURE  alice was disconnected: Kicked for spamming\n"), result.output);
    }

    @Test
    void aWaitEndsAtAQuestionOfTheServer() throws Exception {
        alice.isAsking = true;
        String code = "client(\"alice\");\neventually(seconds(25), () -> server().java(\"3\"), 4);";
        Result result = run("-", code);
        assertTrue(result.output.startsWith("UNSURE  line 2  alice isn't on the server: PackConfirmScreen \"Resource pack\" is open, "
                + "with the buttons [Proceed, Disconnect]. Before"), result.output);
        alice.isAsking = false;
        alice.isAskingInWorld = true;
        result = run("-", code);
        assertTrue(result.output.startsWith("UNSURE  line 2  The server waits for an answer of alice: PackConfirmScreen \"Resource pack\" "
                + "is open, with the buttons [Proceed, Disconnect]. Click one with hover(\"text\") and press(\"left_click\")\n"),
                result.output);
    }

    @Test
    void aPlayerWhoIsJoiningIsWaitedFor() throws Exception {
        alice.isJoining = true;
        Result result = run("-", "client(\"alice\");\neventually(seconds(1), () -> server().java(\"3\"), 4);");
        String line = result.output.lines().findFirst().orElseThrow();
        assertTrue(line.startsWith("UNSURE  line 2  alice isn't on the server: ConnectScreen \"Connecting\" is open. Before"), line);
        assertTrue(line.endsWith(", and expected 4, but was 3 after 1 s"), line);
    }

    @Test
    void anErrorOfTheServerComesAfterTheLostPlayer() throws Exception {
        String code = "client(\"alice\");\nserver().java(\"error\");";
        assertTrue(run("-", code).output.startsWith("UNSURE  line 2  java.lang.NullPointerException\n"));
        alice.disconnected = "You are banned";
        Result result = run("-", code);
        assertTrue(result.output.startsWith("UNSURE  line 2  alice was disconnected: You are banned, and java.lang.NullPointerException\n"),
                result.output);
    }

    @Test
    void exceptionsOfThePluginAreShown() throws Exception {
        Result result = run("-", "server().java(\"log\");\ncheck(true);");
        assertEquals(0, result.exitCode, result.output);
        assertTrue(result.output.endsWith("""
                    the server logged:
                      [12:00:01 ERROR]: Could not pass event
                      java.lang.NullPointerException: oops
                      at shop.Shop.buy(Shop.java:3)
                """), result.output);
    }

    @Test
    void errors() throws Exception {
        write("Shop.java", "void main() {\n    nope();\n}\n");
        Result compile = run("scenarios/Shop.java", "");
        assertEquals(3, compile.exitCode, compile.output);
        assertTrue(compile.output.startsWith("ERROR  Shop.java:2  cannot find symbol\n"), compile.output);
        // nothing has happened in the games
        assertEquals(List.of(), alice.calls);
        assertEquals(3, run("scenarios/Nope.java", "").exitCode);
        assertEquals(3, run("start", "").exitCode);
    }

    @Test
    void aFolderGoesOnAfterAFailure() throws Exception {
        write("a/Bad.java", "check(1, 2);");
        write("Good.java", "check(1, 1);");
        write("Unsure.java", "server();");
        Result result = run("scenarios", "");
        assertEquals(1, result.exitCode, result.output);
        assertEquals("1 PASSED, 1 FAILED (a/Bad.java), 1 UNSURE (Unsure.java)", result.output.lines().toList().getLast());
        Files.delete(project.resolve("scenarios/a/Bad.java"));
        assertEquals(2, run("scenarios", "").exitCode);
        Files.delete(project.resolve("scenarios/Unsure.java"));
        assertEquals(0, run("scenarios", "").exitCode);
        Files.delete(project.resolve("scenarios/Good.java"));
        assertEquals(3, run("scenarios", "").exitCode);
    }

    @Test
    void onlyOneScenarioPlaysAtATime() throws Exception {
        Process first = launch("-", "server().java(\"hang\");");
        while (!server.calls.contains("java.execute")) {
            Thread.sleep(20);
        }
        Result second = run("-", "check(true);");
        assertEquals(3, second.exitCode, second.output);
        assertTrue(second.output.startsWith("ERROR  Another scenario already plays there: scenario (pid " + first.pid() + ")"), second.output);
        first.destroyForcibly().waitFor();
        assertEquals(0, run("-", "check(true);").exitCode);
    }

    @Test
    void theGamesCanBeElsewhere() throws Exception {
        try (FakeGame bob = new FakeGame(project.resolve("elsewhere/bob"), "bob")) {
            Process process = new ProcessBuilder(
                    Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-Dscenario.server=nowhere", "-Dscenario.clients=elsewhere/bob" + File.pathSeparator + "nowhere",
                    "-jar", System.getProperty("scenario-core.jar"), "-"
            ).directory(project.toFile()).redirectErrorStream(true).start();
            try (var out = process.getOutputStream()) {
                // without the plugin, the client counts the ticks
                out.write("client(\"bob\").messages(); delay(ticks(1)); check(1, 1);".getBytes(StandardCharsets.UTF_8));
            }
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertEquals(0, process.waitFor(), output);
            assertTrue(bob.calls.contains("ticks.wait"));
            assertFalse(bob.syncedWithPlugin);
            assertFalse(alice.calls.contains("status"));
        }
    }
}
