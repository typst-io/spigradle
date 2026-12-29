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

package io.typst.scenario.fabric;

import com.google.gson.JsonParser;
import io.typst.scenario.bridge.CodeCompiler;
import io.typst.scenario.bridge.RpcException;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClientCodeTest {
    private final CodeCompiler compiler = ClientCode.createCompiler(getClass().getClassLoader(),
            () -> Stream.of(System.getProperty("java.class.path").split(File.pathSeparator)).map(File::new).toList());

    @AfterEach
    void close() {
        compiler.close();
    }

    private Object run(String code) throws Exception {
        return compiler.compile(code).getConstructor().newInstance().call();
    }

    @Test
    void theClassesOfTheGameNeedNoImport() throws Exception {
        assertEquals(1, run("return new BlockPos(1, 2, 3).getX();"));
        assertEquals("[a]", run("List.of(\"a\").toString()"));
        assertEquals("a", ((Component) run("Component.literal(\"a\")")).getString());
        String error = assertThrows(RpcException.class, () -> compiler.compile("int a = 1;\nreturn Minecraft.nope();")).getMessage();
        assertTrue(error.contains("line 2: cannot find symbol"), error);
    }

    @Test
    void theNamesOfTheSkillExist() throws Exception {
        List<String> lines = Files.readAllLines(Path.of(System.getProperty("scenario.names"))).stream()
                .filter(line -> line.contains(";")).toList();
        assertFalse(lines.isEmpty());
        for (String line : lines) {
            String code = line.contains("var mc") ? line : "var mc = Minecraft.getInstance(); " + line;
            assertEquals("ok", errorOf(code), line);
        }
    }

    private String errorOf(String code) {
        try {
            compiler.compile(code);
            return "ok";
        } catch (RpcException e) {
            return e.getMessage();
        }
    }

    @Test
    void exceptionsHaveTheLineOfTheCode() {
        Exception thrown = assertThrows(IllegalStateException.class, () -> run("int a = 1;\nif (a == 1) throw new IllegalStateException(\"oops\");"));
        assertEquals("java.lang.IllegalStateException: oops\n  at line 2 of the code", ClientCode.describe(thrown));
    }

    private enum Color {
        RED
    }

    @Test
    void values() {
        List<Object> cycle = new ArrayList<>();
        cycle.add(cycle);
        Object value = Arrays.asList(1, 2.5, true, null, "text", Color.RED, Component.literal("§chi"), Optional.of(3), Optional.empty(),
                Map.of("a", new int[]{1, 2}), Double.NaN, cycle);
        assertEquals(JsonParser.parseString("""
                [1, 2.5, true, null, "text", "RED", "hi", 3, null, {"a": [1, 2]}, "NaN", ["(too deep)"]]
                """), ClientValues.of(value));
    }

    @Test
    void nothingOfAReturnedValueIsLeftOut() throws Exception {
        String text = "a".repeat(10_001);
        assertTrue(ClientValues.of(text).getAsString().endsWith("a... (10001 characters)"));
        assertEquals(10_000, ClientValues.ofReturned(text.substring(1)).getAsString().length());
        String error = assertThrows(RpcException.class, () -> ClientValues.ofReturned(text)).getMessage();
        assertTrue(error.startsWith("The returned text has 10001 characters, more than 10000."), error);

        List<Integer> many = Collections.nCopies(1001, 1);
        assertEquals(1001, ClientValues.of(many).getAsJsonArray().size());
        assertEquals(1000, ClientValues.ofReturned(many.subList(0, 1000)).getAsJsonArray().size());
        assertThrows(RpcException.class, () -> ClientValues.ofReturned(many));
    }
}
