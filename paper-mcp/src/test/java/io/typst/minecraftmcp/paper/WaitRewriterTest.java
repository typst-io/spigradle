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

package io.typst.minecraftmcp.paper;

import io.typst.minecraftmcp.bridge.RpcException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// public for the snippets
public class WaitRewriterTest {
    private final ServerClasses classes = new ServerClasses(getClass().getClassLoader(), List::of);
    private final SnippetCompiler compiler = new SnippetCompiler(classes);
    // what the snippets can see of the game
    public static int tick;

    @AfterEach
    void close() {
        compiler.close();
    }

    /**
     * The value, and the ticks that have passed meanwhile.
     */
    private String run(String code) throws Throwable {
        tick = 0;
        SnippetSteps steps = new SnippetSteps(
                compiler.compile("import static io.typst.minecraftmcp.paper.WaitRewriterTest.tick;\n" + code, null));
        for (int ticks = steps.run(); ticks != 0; ticks = steps.run()) {
            tick += ticks;
        }
        return steps.value() + " @" + tick;
    }

    private String errorOf(String code) {
        return assertThrows(RpcException.class, () -> run(code)).getMessage();
    }

    @Test
    void pausesBetweenStatements() throws Throwable {
        assertEquals("[0, 20, 25] @25", run("""
                var ticks = new ArrayList<Integer>();
                ticks.add(tick);
                wait(20);
                ticks.add(tick);
                wait(2 + 3);
                ticks.add(tick);
                return ticks;"""));
        assertEquals("null @5", run("wait(5)"));
        assertEquals("null @1", run("wait(0);"));
        assertEquals("wait(5); @0", run("// wait(5);\nreturn \"wait(5);\";"));
    }

    @Test
    void forGoesOverPrimitiveArrays() throws Throwable {
        for (String type : List.of("int", "long", "double", "float", "char", "byte", "short")) {
            assertEquals("5 @2", run("long sum = 0;\nfor (" + type + " x : new " + type + "[]{2, 3}) { wait(1); sum += x; }\nreturn sum;"));
        }
        assertEquals("1 @2", run("int n = 0;\nfor (boolean x : new boolean[]{true, false}) { wait(1); if (x) n++; }\nreturn n;"));
        assertEquals("2.5 @2", run("double sum = 0;\nfor (var x : new int[]{2, 3}) { wait(1); sum += x / 2.0; }\nreturn sum;"));
        assertEquals("[2, 9] @2", run("var a = new int[]{2, 3};\nvar log = new ArrayList<>();\nfor (long x : a) { a[1] = 9; wait(1); log.add(x); }\nreturn log;"));
        assertEquals("null @0", run("for (int x : new int[0]) wait(1);"));
    }

    @Test
    void whileWaitsForACondition() throws Throwable {
        assertEquals("done @12", run("while (tick < 12) wait(1);\nreturn \"done\";"));
        assertEquals("null @0", run("while (tick < 0) { wait(1); }"));
        assertEquals("40 @40", run("while (true) { wait(20); if (tick >= 40) break; }\nreturn tick;"));
        assertEquals("30 @30", run("while (true) { wait(10); if (tick < 30) continue; return tick; }"));
        assertEquals("5 @5", run("do { wait(5); } while (tick < 3);\nreturn tick;"));
        // without a deep stack
        assertEquals("100000 @100000", run("while (tick < 100_000) wait(1);\nreturn tick;"));
    }

    @Test
    void forLoopsWait() throws Throwable {
        assertEquals("[0@0, 1@5, 2@10] @15", run("""
                var log = new ArrayList<String>();
                for (int i = 0; i < 3; i++) {
                    log.add(i + "@" + tick);
                    wait(5);
                }
                return log;"""));
        assertEquals("[a, c] @2", run("""
                var log = new ArrayList<String>();
                for (String name : List.of("a", "b", "c", "d")) {
                    if (name.equals("b")) continue;
                    if (name.equals("d")) break;
                    wait(1);
                    log.add(name);
                }
                return log;"""));
        assertEquals("6 @3", run("int[] sum = {0};\nfor (long i = 1; ; i++) { if (i > 3) break; sum[0] += i; wait(1); }\nreturn sum[0];"));
        assertEquals("[1, 2] @2", run("var log = new ArrayList<>();\nfor (var x : new Integer[]{1, 2}) { wait(1); log.add(x); }\nreturn log;"));
    }

    @Test
    void variablesOfForLoopsCanBeChanged() throws Throwable {
        assertEquals("[0, 1, 2, 5, 6] @5", run("""
                var log = new ArrayList<Integer>();
                for (int i = 0; i < 7; i++) {
                    if (i == 3) i = 5;
                    wait(1);
                    log.add(i);
                }
                return log;"""));
        assertEquals("[a!, b!] @2", run("""
                var log = new ArrayList<String>();
                for (String name : List.of(" a", "b ")) {
                    name = name.strip();
                    wait(1);
                    name += "!";
                    log.add(name);
                }
                return log;"""));
        assertEquals("0-9 1-8 2-7  @3", run("""
                var log = new StringBuilder();
                for (int i = 0, j = 9; j - i > 4; i++, j--) {
                    wait(1);
                    log.append(i).append('-').append(j).append(' ');
                }
                return log;"""));
        assertEquals("[x, y] @2", run("""
                var log = new ArrayList<String>();
                for (Iterator<String> names = List.of("x", "y").iterator(); names.hasNext(); ) {
                    wait(1);
                    log.add(names.next());
                }
                return log;"""));
        assertEquals("3 @3", run("int i;\nfor (i = 0; i < 3; i++) wait(1);\nreturn i;"));
        assertEquals("3 @3", run("int n = 0;\nfor (; ; ) { wait(1); if (++n == 3) break; }\nreturn n;"));
    }

    @Test
    void numbersAreComparedByTheirValue() throws Throwable {
        assertEquals("true @1", run("""
                var a = "x".repeat(1000).length();
                var b = List.of(1000).get(0).intValue();
                a++;
                b++;
                wait(1);
                return a == b;"""));
        assertEquals("[999] @1001", run("""
                var log = new ArrayList<>();
                int end = 999;
                for (int i = 0; i <= 1000; i++) {
                    if (tick < 0) end++;
                    if (i == end) log.add(i);
                    wait(1);
                }
                return log;"""));
    }

    @Test
    void branchesAndNestedLoopsWait() throws Throwable {
        String code = """
                var log = new ArrayList<Object>();
                for (int x = 0; x < 3; x++) {
                    for (int y = 0; y < 3; y++) {
                        if (y == 1) {
                            wait(1);
                            continue;
                        } else if (x == 1) {
                            wait(10);
                            break;
                        }
                        switch (x) {
                            case 0: log.add("zero"); break;
                            default: log.add(x * 10 + y);
                        }
                    }
                    log.add(tick);
                }
                { wait(100); }
                return log;""";
        assertEquals("[zero, zero, 1, 11, 20, 22, 12] @112", run(code));
        assertEquals("else @0", run("if (tick > 0) wait(5); else return \"else\";\nreturn 1;"));
        assertEquals("1 @5", run("if (tick == 0) wait(5);\nreturn 1;"));
    }

    @Test
    void triesWait() throws Throwable {
        assertEquals("[body 5, caught boom, finally, after] @5", run("""
                var log = new ArrayList<String>();
                try {
                    wait(5);
                    log.add("body " + tick);
                    if (tick > 0) throw new IllegalStateException("boom");
                } catch (IllegalArgumentException e) {
                    log.add("wrong");
                } catch (IllegalStateException | Error e) {
                    log.add("caught " + e.getMessage());
                } finally {
                    log.add("finally");
                }
                log.add("after");
                return log;"""));
        assertEquals("[0, f, 1, f, 2, f] @5", run("""
                var log = new ArrayList<Object>();
                for (int i = 0; ; i++) {
                    try {
                        log.add(i);
                        if (i == 1) continue;
                        wait(2);
                        if (i == 2) break;
                    } catch (Exception e) {
                        wait(100);
                    } finally {
                        log.add("f");
                        if (tick == 4) tick++;
                    }
                }
                return log;"""));
        assertEquals("late @10", run("try { throw new java.io.IOException(); } catch (java.io.IOException e) { wait(10); return \"late\"; }"));
        Throwable thrown = assertThrows(IllegalStateException.class,
                () -> run("try {\n wait(1);\n throw new IllegalStateException();\n}\ncatch (IllegalArgumentException e) {}"));
        assertTrue(classes.describe(thrown).contains("at line 4 of the code"), classes.describe(thrown));
        String error = errorOf("try {\n wait(1);\n} catch (Exception e) {\n nope();\n}\nfinally {\n nope2();\n}");
        assertTrue(error.contains("line 5: cannot find symbol") && error.contains("line 8: cannot find symbol"), error);
    }

    @Test
    void finallyWaits() throws Throwable {
        assertEquals("[body, f1, f3, after] @3", run("""
                var log = new ArrayList<String>();
                try {
                    log.add("body");
                } finally {
                    log.add("f" + (tick + 1));
                    wait(2);
                    log.add("f" + (tick + 1));
                    wait(1);
                }
                log.add("after");
                return log;"""));
        assertEquals("value @4", run("try { return \"value\"; } finally { wait(4); }"));
        assertEquals("other @4", run("try { return \"value\"; } finally { wait(4); if (tick == 4) return \"other\"; }"));
        assertThrows(IllegalStateException.class, () -> run("try { throw new IllegalStateException(); } finally { wait(4); }"));
        assertEquals("[0, f, 1, f] @4", run("""
                var log = new ArrayList<Object>();
                for (int i = 0; ; i++) {
                    try { log.add(i); if (i == 1) break; continue; } finally { wait(2); log.add("f"); }
                }
                return log;"""));
    }

    @Test
    void resourcesAreClosedAfterTheWait() throws Throwable {
        String resources = """
                class Resource implements AutoCloseable {
                    final String name;
                    final boolean fails;
                    final List<Object> log;
                    Resource(String name, boolean fails, List<Object> log) { this.name = name; this.fails = fails; this.log = log; }
                    public void close() { log.add("close " + name + " " + tick); if (fails) throw new IllegalStateException(name); }
                }
                var log = new ArrayList<Object>();
                """;
        assertEquals("[body 5, close b 5, close a 5, end] @5", run(resources + """
                var b = new Resource("b", false, log);
                try (var a = new Resource("a", false, log); b) {
                    wait(5);
                    log.add("body " + tick);
                }
                log.add("end");
                return log;"""));
        assertEquals("[close a 5, IllegalArgumentException [java.lang.IllegalStateException: a], finally] @6", run(resources + """
                try (Resource a = new Resource("a", true, log)) {
                    wait(5);
                    throw new IllegalArgumentException();
                } catch (RuntimeException e) {
                    log.add(e.getClass().getSimpleName() + " " + Arrays.toString(e.getSuppressed()));
                } finally {
                    wait(1);
                    log.add("finally");
                }
                return log;"""));
        assertEquals("[close a 1, a] @1", run(resources
                + "try (var a = new Resource(\"a\", true, log)) { wait(1); } catch (IllegalStateException e) { log.add(e.getMessage()); }\nreturn log;"));
    }

    @Test
    void switchesWait() throws Throwable {
        String arrows = """
                var log = new ArrayList<Object>();
                for (int i = 0; i < 5; i++) {
                    switch (i) {
                        case 0 -> wait(10);
                        case 1, 2 -> {
                            int n = i;
                            wait(1);
                            n++;
                            if (n == 2) break;
                            log.add("n" + n);
                        }
                        case 3 -> { if (tick > 0) continue; }
                        default -> log.add("default");
                    }
                    log.add(i + "@" + tick);
                }
                return log;""";
        assertEquals("[0@10, 1@11, n3, 2@12, default, 4@12] @12", run(arrows));
        String colons = """
                var log = new ArrayList<Object>();
                for (String name : List.of("a", "b", "c", "d", "e")) {
                    switch (name) {
                        case "a":
                            wait(1);
                            log.add("a");
                        case "b":
                            log.add("a or b");
                            break;
                        case "c":
                        case "d": {
                            int n = 1;
                            wait(2);
                            n++;
                            if (name.equals("d")) return log + " " + n;
                            continue;
                        }
                        default:
                            log.add("never");
                    }
                    log.add(name + "@" + tick);
                }
                return log;""";
        assertEquals("[a, a or b, a@1, a or b, b@1] 2 @5", run(colons));
        assertEquals("1 @0", run("switch (tick) { case 5: wait(5); }\nreturn 1;"));
        assertEquals("line 5: ", errorOf("switch (tick) {\n case 0:\n  wait(1);\n  nope();\n}").substring(24).lines().skip(1)
                .findFirst().orElseThrow().substring(0, 8));
    }

    @Test
    void labelsWork() throws Throwable {
        assertEquals("[0-0, 1-0, 1-1, 2-0] @4", run("""
                var log = new ArrayList<Object>();
                outer:
                for (int x = 0; x < 9; x++) {
                    for (int y = 0; y < 9; y++) {
                        if (y > x) continue outer;
                        log.add(x + "-" + y);
                        wait(1);
                        if (x == 2) break outer;
                    }
                }
                return log;"""));
        assertEquals("1 @1", run("a: while (true) { wait(1); for (int i = 0; ; i++) { if (i == 3) break a; } }\nreturn 1;"));
        assertEquals("2 @1", run("a: { wait(1); if (tick == 1) break a; return 1; }\nreturn 2;"));
        assertEquals("3 @1", run("wait(1);\nint n = 0;\na: while (true) { while (true) { if (++n == 3) break a; } }\nreturn n;"));
    }

    @Test
    void onlyTheCleanupRunsAfterAStop() throws Throwable {
        tick = 0;
        SnippetSteps steps = new SnippetSteps(compiler.compile("import static io.typst.minecraftmcp.paper.WaitRewriterTest.tick;\n"
                + "try { while (true) { try { wait(5); tick = 100; } catch (Throwable e) { tick = 100; } finally { tick++; wait(7); tick++; } } }"
                + " finally { tick *= 10; }", null));
        assertEquals(5, steps.run());
        assertEquals(7, steps.stop());
        assertEquals(1, tick);
        assertEquals(0, steps.run());
        assertEquals(20, tick);
        assertEquals(0, steps.stop());
        assertEquals(20, tick);
    }

    @Test
    void variablesCanBeChanged() throws Throwable {
        assertEquals("3 @3", run("int n = 0;\nwhile (tick < 3) { wait(1); n++; }\nreturn n;"));
        assertEquals("[4, -2, 7, x!, null, true, 2.5, 5] @1", run("""
                int a = 1, b = -1, c = 7;
                long d = 0;
                String text = "x", none;
                none = null;
                boolean isDone = false;
                var e = 1.5;
                var f = -1;
                wait(1);
                a += 3; b = b * 2; text += "!"; isDone = !isDone; e++; d = 5; f = 3;
                return Arrays.asList(a, b, c, text, none, isDone, e, d);"""));
        assertEquals("[b, a] [9] [2] @2", run("""
                List<String> names = new ArrayList<>();
                var other = List.of(1);
                int[] array = {1};
                for (String name : List.of("a", "b")) {
                    List<String> next = new ArrayList<>();
                    next.add(name);
                    wait(1);
                    next.addAll(names);
                    names = next;
                    other = List.of(9);
                    array = new int[]{2};
                    next = null;
                }
                return names + " " + other + " " + Arrays.toString(array);"""));
        // the same name in two scopes, as a method, and in a lambda
        assertEquals("[1, 11, 2] @2", run("""
                var log = new ArrayList<Integer>();
                { int size = 0; wait(1); size++; log.add(size); }
                { int size = 10; wait(1); size++; log.add(size); }
                int size = 1;
                size++;
                java.util.function.IntSupplier get = () -> size;
                if (tick < 0) wait(1);
                log.add(get.getAsInt());
                return log;"""));
        assertTrue(errorOf("int n =\n  0;\nn++;\nwait(1);\nnope(n);").contains("line 6: cannot find symbol"));
    }

    @Test
    void errorsHaveTheLinesOfTheCode() {
        Throwable thrown = assertThrows(IllegalStateException.class, () -> run("""
                int a = 1;
                while (tick < 3)
                    wait(1);
                for (int i = 0;
                     i < 2;
                     i++) {
                    wait(1);
                }
                if (a == 1) {
                    wait(1);
                    throw new IllegalStateException("boom");
                }"""));
        // the first line is the import
        assertEquals("java.lang.IllegalStateException: boom\n  at line 12 of the code", classes.describe(thrown));
        assertTrue(errorOf("wait(1);\nwhile (tick < 3) {\n    wait(1);\n    nope();\n}").contains("line 5: cannot find symbol"));
        assertTrue(errorOf("wait(1);\nint a = ;").contains("line 3: illegal start of expression"));
    }

    @Test
    void unsupportedPlacesAreExplained() {
        for (String code : List.of("List.of(1).forEach(x -> {\n wait(1); });", "Runnable r = () -> {\n wait(1); };",
                "synchronized (List.of()) {\n wait(1); }", "new Object() { void run() {\n wait(1); } }.run();")) {
            String error = errorOf(code);
            assertTrue(error.startsWith("line 3: wait() has to be a statement of its own"), error);
        }
    }
}
