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

package io.typst.scenario.paper;

import io.typst.scenario.bridge.CodeCompiler;
import io.typst.scenario.bridge.RpcException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SnippetCompilerTest {
    private final ServerClasses classes = new ServerClasses(getClass().getClassLoader(), List::of);
    private final SnippetCompiler compiler = new SnippetCompiler(classes);

    @AfterEach
    void close() {
        compiler.close();
    }

    private Object run(String code) throws Exception {
        return compiler.compile(code, null).call();
    }

    private String errorOf(String code) {
        return assertThrows(RpcException.class, () -> compiler.compile(code, null)).getMessage();
    }

    @Test
    void theCodeThatWarmsItUpCompiles() throws Exception {
        // nobody would notice otherwise
        compiler.compile(ScenarioPlugin.TYPICAL_CODE + "// 1", null);
    }

    @Test
    void longTexts() throws Exception {
        String text = "a \\\" ; \"\" ".repeat(5000);
        assertEquals(1, run("String text = \"\"\"\n" + text + "\"\"\"; return text.isEmpty() ? 0 : 1"));
    }

    @Test
    void theSameCodeStartsAgain() throws Exception {
        String code = "class Counter { static int count; } return ++Counter.count;";
        assertEquals(1, run(code));
        assertEquals(1, run(code));
    }

    @Test
    void returnCanBeLeftOut() throws Exception {
        assertEquals(3, run("return 1 + 2;"));
        assertNull(run("int a = 1;"));
        assertNull(run(""));
        assertEquals(1, run("if (EntityType.COW.isAlive()) return 1; // comment"));
        assertThrows(IllegalStateException.class, () -> run("throw new IllegalStateException();"));
    }

    @Test
    void expressionsAndTheLastSemicolonAreCompleted() throws Exception {
        assertEquals(3, run("1 + 2"));
        assertEquals(3, run("import static java.lang.Math.max;\nmax(1, 3) // comment"));
        assertEquals(3, run("int a = 1; return a + 2"));
        assertEquals(3, run("return 3; // comment"));
        assertEquals(3, run("Math.max(1, 3);"));
        assertArrayEquals(new int[]{1, 2}, (int[]) run("new int[]{1, 2}"));
        assertNull(run("System.gc()"));
        assertNull(run("System.gc();"));
        String lambda = errorOf("List.of(1).stream().filter(it -> { var x = it; return x.nope(); }).count() > 0");
        assertTrue(lambda.contains("symbol:   method nope()"), lambda);
        assertTrue(errorOf("a + 1").contains("symbol:   variable a"));
        assertTrue(errorOf("return a").contains("symbol:   variable a"));
        assertTrue(errorOf("int b = 1;\nreturn a").contains("line 2: cannot find symbol"));
    }

    @Test
    void importsCanComeFirst() throws Exception {
        assertEquals(List.of(1), run("""
                // a comment
                import java.util.stream.Stream;
                import static java.util.stream.Collectors.*;

                /* another
                   comment */
                return Stream.of(1).collect(toList());"""));
        assertEquals("important", run("String important = \"important\"; return important;"));
    }

    @Test
    void everyPackageOfBukkitIsImported() throws Exception {
        assertEquals("BossBar", run("org.bukkit.boss.BossBar.class == BossBar.class ? BossBar.class.getSimpleName() : null"));
        assertEquals("DamageSource", run("DamageSource.class.getSimpleName()"));
        // the one before 1.13
        assertEquals("org.bukkit.block.data.type.Door", run("Door.class.getName()"));
    }

    @Test
    void typesInSeveralPackagesAreUsable() throws Exception {
        assertEquals("org.bukkit.block.Chest", run("Chest.class.getName()"));
        assertEquals("org.bukkit.block.data.type.Chest",
                run("import org.bukkit.block.data.type.Chest;\nreturn Chest.class.getName();"));
        assertEquals("java.util.Vector", run("import java.util.Vector;\nreturn Vector.class.getName();"));
        // none of them is the obvious one
        assertTrue(errorOf("Damageable.class").contains("reference to Damageable is ambiguous"));
        assertEquals(1.0, run("return new Vector(1, 0, 0).length();"));
        assertEquals(0, run("Comparator<Integer> order = Comparator.naturalOrder(); return order.compare(1, 1);"));
    }

    @Test
    void nothingIsCompiledAfterClosing() throws Exception {
        assertEquals(1, run("1"));
        compiler.close();
        assertTrue(errorOf("1").contains("The server is stopping"));
    }

    @Test
    void localClassesAndLambdasWork() throws Exception {
        assertEquals(2, run("""
                class Counter { int count; }
                Counter counter = new Counter();
                Runnable increase = () -> counter.count++;
                increase.run();
                increase.run();
                return counter.count;"""));
    }

    @Test
    void compileErrorsHaveTheLinesOfTheCode() {
        String error = errorOf("import java.util.function.Supplier;\n\nint a = 1;\nreturn b;");
        assertTrue(error.contains("line 4: cannot find symbol"), error);
        assertTrue(error.contains("symbol:   variable b"), error);
        assertTrue(errorOf("return b;").contains("line 1: cannot find symbol"));
        assertTrue(errorOf("import foo.Bar;\nreturn 1;").contains("line 1: package foo does not exist"));
        assertTrue(errorOf("int a = 1;\nif (true) {").contains("line 2: "));
    }

    @Test
    void exceptionsHaveTheLinesOfTheCode() {
        Exception thrown = assertThrows(Exception.class, () -> run("""
                import java.util.function.Supplier;
                Supplier<Object> fail = () -> {
                    throw new IllegalStateException("broken", new RuntimeException("cause"));
                };
                return fail.get();"""));
        assertEquals("""
                java.lang.IllegalStateException: broken
                  at line 3 of the code
                  at line 5 of the code
                Caused by: java.lang.RuntimeException: cause
                  at line 3 of the code
                  at line 5 of the code""", classes.describe(thrown));
    }

    @Test
    void exceptionsHaveTheNamesOfTheVariables() {
        Exception thrown = assertThrows(Exception.class, () -> run("String owner = null;\nreturn owner.length();"));
        assertTrue(thrown.getMessage().contains("\"owner\" is null"), thrown.getMessage());
    }

    @Test
    void theClassesOfTheChosenPluginComeFirst(@TempDir Path dir) throws Exception {
        Map<String, List<URLClassLoader>> plugins = new LinkedHashMap<>();
        for (String version : List.of("4", "7")) {
            Path folder = Files.createDirectories(dir.resolve(version));
            // they don't even have the same methods
            Path source = Files.writeString(folder.resolve("Pool.java"), "package pool; public class Pool { public static String v"
                    + version + "() { return \"" + version + "\"; } }");
            assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", folder.toString(), source.toString()));
            plugins.put("Plugin" + version, List.of(new URLClassLoader(new URL[]{folder.toUri().toURL()}, getClass().getClassLoader())));
        }
        ServerClasses both = new ServerClasses(getClass().getClassLoader(),
                () -> plugins.values().stream().flatMap(List::stream).toList(), name -> plugins.getOrDefault(name, List.of()));
        SnippetCompiler bothCompiler = new SnippetCompiler(both);
        assertEquals("4", bothCompiler.compile("return pool.Pool.v4();", null).call());
        assertThrows(RpcException.class, () -> bothCompiler.compile("return pool.Pool.v7();", null));
        assertEquals("7", bothCompiler.compile("return pool.Pool.v7();", "Plugin7").call());
        assertEquals("4", bothCompiler.compile("return pool.Pool.v4();", "Plugin4").call());
        assertEquals("There is no plugin Nope that is enabled",
                assertThrows(RpcException.class, () -> bothCompiler.compile("return 1;", "Nope")).getMessage());
        bothCompiler.close();
        for (List<URLClassLoader> loaders : plugins.values()) {
            loaders.get(0).close();
        }
    }

    @Test
    void classesOfPluginsAreAvailable(@TempDir Path dir) throws Exception {
        Path source = Files.writeString(dir.resolve("Api.java"), """
                package plugin;
                public class Api {
                    public static String name() { return "api"; }
                    public static void fail() { throw new IllegalStateException(); }
                }""");
        assertEquals(0, ToolProvider.getSystemJavaCompiler()
                .run(null, null, null, "-d", dir.toString(), source.toString()));
        try (URLClassLoader plugin = new URLClassLoader(new URL[]{dir.toUri().toURL()}, getClass().getClassLoader())) {
            ServerClasses withPlugin = new ServerClasses(getClass().getClassLoader(), () -> List.of(plugin));
            SnippetCompiler withPluginCompiler = new SnippetCompiler(withPlugin);
            assertEquals("api", withPluginCompiler.compile("return plugin.Api.name();", null).call());
            assertEquals(plugin, withPlugin.find("plugin.Api").getClassLoader());
            Exception thrown = assertThrows(IllegalStateException.class,
                    () -> withPluginCompiler.compile("plugin.Api.fail();", null).call());
            String description = withPlugin.describe(thrown);
            assertEquals("""
                    java.lang.IllegalStateException
                      at plugin.Api.fail(Api.java:4)
                      at line 1 of the code""", description);
            withPluginCompiler.close();
        }
        assertThrows(ClassNotFoundException.class, () -> classes.find("plugin.Api"));
        assertFalse(classes.classpath().isEmpty());
    }

    @Test
    void findsOutWhetherThereAreSeveralStatements() {
        for (String code : List.of("a(); b();", "int x = 1;\nreturn x;", "import a.B;\nvar x = 1; return x;", "a(\";\"); b();")) {
            assertTrue(CodeCompiler.hasSeveralStatements(code), code);
        }
        for (String code : List.of("1 + 1", "a();", "a(() -> { b(); c(); });", "\"a; b\"", "a('\\''); // b(); c();", "a(); /* b(); */",
                "import a.B;\nnew B();", "\"\"\"\n;\"; a\"\"\"", "\"\\\";\" + 1")) {
            assertFalse(CodeCompiler.hasSeveralStatements(code), code);
        }
    }
}
